# NeuralGate

A horizontally-scalable sentiment-analysis service built as two containers on Kubernetes: a **Spring Boot gateway** that handles caching and persistence, and a **Python inference worker** that runs a DistilBERT model.

The interesting part isn't the model — it's the plumbing. A CPU-bound ML worker is the expensive, slow component, so the gateway shields it with a Redis cache, logs every live inference to PostgreSQL, and a HorizontalPodAutoscaler adds worker replicas when CPU climbs.

---

## Architecture

```
                    POST /api/v1/analyze
                            │
                            ▼
              ┌─────────────────────────────┐
              │   spring-boot-gateway       │  NodePort 30080 → 8080
              │   (GatewayController)       │
              └─────────────────────────────┘
                   │        │          │
        ┌──────────┘        │          └───────────┐
        ▼                   ▼                      ▼
  ┌───────────┐      ┌─────────────┐        ┌──────────────┐
  │   Redis   │      │ PostgreSQL  │        │ python-      │
  │  (cache)  │      │ prediction_ │        │ inference    │
  │           │      │    logs     │        │ :5000        │
  └───────────┘      └─────────────┘        └──────────────┘
   hit → return       every live             DistilBERT SST-2
   immediately        inference logged       HPA: 1→5 replicas @ 50% CPU
```

**Request flow** (`GatewayController.analyzeText`):

1. Reject the request if `text` is missing or blank → `400`.
2. Look up `text` in Redis. On a hit, return immediately with `source: REDIS_CACHE` — the worker is never called.
3. On a miss, `POST` to the inference worker, save a `PredictionLog` row to PostgreSQL, write the prediction into Redis, return `source: LIVE_INFERENCE`.
4. Any failure talking to the worker is caught and returned as `500` with a generic message, so a dead worker can't take down the gateway.

The Redis key is the raw input text; the value is the prediction label only.

---

## Components

| Path | What it is |
| --- | --- |
| `spring_boot-gateway/` | Spring Boot 3.4.4, Java 21. REST gateway, JPA persistence, Redis cache. |
| `python-inference-worker/` | FastAPI + Transformers. Loads `distilbert-base-uncased-finetuned-sst-2-english` at startup. |
| `k8s-manifests/` | Deployments, Services, and the HPA. |

### API

**`POST /api/v1/analyze`**

```json
{ "text": "This is a great product!" }
```

Live inference response:

```json
{
  "gateway": "spring-boot-dispatcher",
  "ai_results": {
    "text": "This is a great product!",
    "prediction": "POSITIVE",
    "confidence": 0.9987,
    "processed_by": "python-inference-deployment-7d4f8b9c6-xk2mn"
  },
  "source": "LIVE_INFERENCE"
}
```

Cached response — note it carries **only** the label, since that's all Redis stores:

```json
{
  "gateway": "spring-boot-dispatcher",
  "ai_results": { "prediction": "POSITIVE" },
  "source": "REDIS_CACHE"
}
```

`processed_by` is the worker's pod hostname, which makes load-balancing across HPA replicas visible from the response itself.

### Data model

`prediction_logs` — `id`, `text` (TEXT), `prediction`, `confidence`, `created_at`. Schema is managed by Hibernate (`ddl-auto=update` in the cluster).

---

## Configuration

`application.properties` deliberately contains almost nothing — the gateway is configured entirely through environment variables, supplied by the Deployment manifest in the cluster and by Testcontainers in tests.

| Variable | Purpose |
| --- | --- |
| `SPRING_DATASOURCE_URL` / `_USERNAME` / `_PASSWORD` | PostgreSQL connection |
| `SPRING_DATA_REDIS_HOST` / `_PASSWORD` | Redis connection |
| `SPRING_JPA_HIBERNATE_DDL_AUTO` | Schema management (`update` in cluster) |
| `PYTHON_INFERENCE_URL` | Worker endpoint. Defaults to `http://python-inference-service:5000/predict` |

Because there are no local defaults for the datasource, **the gateway will not start without a reachable PostgreSQL** — set the variables above, or run the stack in Kubernetes as below.

---

## Running on Kubernetes

Assumes a local cluster (minikube, kind, or Docker Desktop) with `metrics-server` enabled — the HPA has no CPU metrics to scale on without it.

### 1. Stateful dependencies

Redis and PostgreSQL aren't in this repo; the manifests expect Bitnami Helm releases named `neural-cache` and `neural-db`, which produce the service names and secret keys referenced in `k8s-manifests/spring_boot-gateway.yaml`:

```bash
helm install neural-cache bitnami/redis
helm install neural-db bitnami/postgresql
```

The gateway reads passwords straight from the secrets those charts create (`neural-cache-redis` / `redis-password`, `neural-db-postgresql` / `postgres-password`).

### 2. Build the images

Both Deployments use `imagePullPolicy: Never`, so images must exist in the cluster's own Docker daemon — there's no registry in the loop.

```bash
# minikube: build directly into the cluster daemon
eval $(minikube docker-env)

docker build -t spring_boot-gateway:latest ./spring_boot-gateway
docker build -t python-inference:latest    ./python-inference-worker
```

The worker's Dockerfile downloads the DistilBERT weights **at build time**, so the image is large but pods start without a cold model download — the difference between a pod that's ready in seconds and one that stalls on every scale-up event.

### 3. Deploy

```bash
kubectl apply -f k8s-manifests/
kubectl get pods -w
```

### 4. Call it

```bash
curl -X POST http://$(minikube ip):30080/api/v1/analyze \
  -H "Content-Type: application/json" \
  -d '{"text": "Kubernetes is incredibly powerful!"}'
```

Send it twice — the second response flips to `"source": "REDIS_CACHE"`.

### Watching the autoscaler

```bash
kubectl get hpa python-inference-hpa -w
```

Drive load with **distinct** strings; identical text is served from cache and never reaches the worker, so the CPU never moves.

---

## Tests

```bash
cd spring_boot-gateway && ./mvnw test
```

Requires a running Docker daemon — everything but the controller unit tests uses Testcontainers against real engines rather than in-memory substitutes.

| Suite | Scope |
| --- | --- |
| `GatewayControllerTest` | `@WebMvcTest` with Mockito. Cache hit/miss, missing field, worker down. Asserts the worker and repository are never touched on a cache hit. |
| `PredictionRepositoryTest` | `@DataJpaTest` against a real PostgreSQL container. Persistence, ID generation, long text, confidence boundaries. |
| `RedisCacheTest` | Real Redis container. Set/get, miss, overwrite, TTL expiry, Unicode keys. |
| `EndToEndIntegrationTest` | Whole app + PostgreSQL + Redis containers, with WireMock standing in for the worker. Verifies the full path and that a repeated request calls the worker exactly once. |

---

## Known gaps

Honest notes on what isn't done yet:

- **Cache entries never expire.** The controller calls `set(text, prediction)` with no TTL, so Redis grows without bound. `RedisCacheTest` covers TTL behaviour, but nothing in the application actually sets one.
- **Cached responses lose data.** Only the label is stored, so a cache hit can't return `confidence` or `processed_by`. Callers see a different response shape depending on cache state.
- **No health probes.** Neither Deployment defines readiness or liveness probes. The worker spends its startup loading the model, so Kubernetes will route traffic to a pod that isn't ready to serve.
- **No resource requests on the gateway.** Only the worker declares requests/limits — the gateway is unbounded, and couldn't be autoscaled on CPU as-is.
- **Errors are flattened.** Every worker-side failure becomes the same `500`; a timeout, a connection refusal, and a malformed response are indistinguishable to the caller.
- Some test comments reference "Spring Boot 4" and `@MockBean` removal. The project is on Spring Boot 3.4.4; `@MockitoBean` is correct there, so the code is right and the comments are misleading.