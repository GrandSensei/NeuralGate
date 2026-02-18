package org.webserver.spring_bootgateway.integrations;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;  // ← explicit, no wildcard
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.webserver.spring_bootgateway.repositories.PredictionRepository;

import static com.github.tomakehurst.wiremock.client.WireMock.*;   // WireMock: stubFor, aResponse, verify etc.
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Full End-to-End Integration Tests.
 *
 * Boots the ENTIRE Spring Boot application with:
 *   - Real PostgreSQL container (Testcontainers)
 *   - Real Redis container (Testcontainers)
 *   - WireMock server acting as the Python inference service
 *
 * KEY FIX: MockMvcRequestBuilders is imported explicitly (not via wildcard)
 * to avoid the ambiguous post() collision with WireMock's static post().
 * All MockMvc calls now use MockMvcRequestBuilders.post(...) directly.
 * WireMock calls use WireMock.post(...) from the wildcard import above.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class EndToEndIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("neuralgate_e2e")
            .withUsername("e2e_user")
            .withPassword("e2e_password");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    static WireMockServer wireMockServer;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PredictionRepository predictionRepository;

    @BeforeAll
    static void startWireMock() {
        wireMockServer = new WireMockServer(wireMockConfig().dynamicPort());
        wireMockServer.start();
        WireMock.configureFor("localhost", wireMockServer.port());
    }

    @AfterAll
    static void stopWireMock() {
        wireMockServer.stop();
    }

    @BeforeEach
    void resetWireMock() {
        wireMockServer.resetAll();
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        registry.add("python.inference.url",
                () -> "http://localhost:" + wireMockServer.port() + "/predict");
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 1: Full happy path
    // ─────────────────────────────────────────────────────────────
    @Test
    @Order(1)
    @DisplayName("E2E: New text flows through gateway → Python → PostgreSQL → response")
    void newTextShouldFlowThroughEntirePipeline() throws Exception {
        // WireMock.post() — from WireMock's wildcard import
        stubFor(WireMock.post(urlEqualTo("/predict"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "text": "This is a great product!",
                                  "prediction": "POSITIVE",
                                  "confidence": 0.9987,
                                  "processed_by": "wiremock-pod"
                                }
                                """)));

        // MockMvcRequestBuilders.post() — fully qualified to avoid collision
        mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\": \"This is a great product!\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("LIVE_INFERENCE"))
                .andExpect(jsonPath("$.ai_results.prediction").value("POSITIVE"))
                .andExpect(jsonPath("$.ai_results.confidence").value(0.9987));

        assertThat(predictionRepository.findAll())
                .anyMatch(log -> log.getText().equals("This is a great product!")
                        && log.getPrediction().equals("POSITIVE"));

        verify(1, postRequestedFor(urlEqualTo("/predict")));
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 2: Same text twice — second call hits Redis cache
    // ─────────────────────────────────────────────────────────────
    @Test
    @Order(2)
    @DisplayName("E2E: Identical request served from Redis on second call")
    void identicalRequestShouldBeServedFromCacheOnSecondCall() throws Exception {
        String text = "Kubernetes is incredibly powerful!";

        stubFor(WireMock.post(urlEqualTo("/predict"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "text": "%s",
                                  "prediction": "POSITIVE",
                                  "confidence": 0.9951,
                                  "processed_by": "wiremock-pod"
                                }
                                """.formatted(text))));

        // First request — live inference
        mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\": \"%s\"}".formatted(text)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("LIVE_INFERENCE"));

        // Second request — same text, should now come from Redis
        mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\": \"%s\"}".formatted(text)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("REDIS_CACHE"));

        // Python called exactly once despite two requests
        verify(1, postRequestedFor(urlEqualTo("/predict")));
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 3: Python returns 500 — gateway returns 5xx
    // ─────────────────────────────────────────────────────────────
    @Test
    @Order(3)
    @DisplayName("E2E: Python service failure returns 5xx to client")
    void pythonServiceFailureShouldReturn5xx() throws Exception {
        stubFor(WireMock.post(urlEqualTo("/predict"))
                .willReturn(aResponse().withStatus(500)));

        mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\": \"This will fail.\"}"))
                .andExpect(status().is5xxServerError());
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 4: Multiple distinct requests produce multiple DB records
    // ─────────────────────────────────────────────────────────────
    @Test
    @Order(4)
    @DisplayName("E2E: Multiple distinct requests produce multiple DB records")
    void multipleDistinctRequestsShouldProduceMultipleDbRecords() throws Exception {
        String[] texts = {
                "First unique sentence.",
                "Second unique sentence.",
                "Third unique sentence."
        };

        for (String text : texts) {
            stubFor(WireMock.post(urlEqualTo("/predict"))
                    .willReturn(aResponse()
                            .withStatus(200)
                            .withHeader("Content-Type", "application/json")
                            .withBody("""
                                    {"text": "%s", "prediction": "POSITIVE",
                                     "confidence": 0.95, "processed_by": "pod"}
                                    """.formatted(text))));

            mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/analyze")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\": \"%s\"}".formatted(text)))
                    .andExpect(status().isOk());

            wireMockServer.resetAll();
        }

        long count = predictionRepository.findAll().stream()
                .filter(log -> log.getText().startsWith("First unique")
                        || log.getText().startsWith("Second unique")
                        || log.getText().startsWith("Third unique"))
                .count();

        assertThat(count).isEqualTo(3);
    }
}