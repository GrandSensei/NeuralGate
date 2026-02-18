package org.webserver.spring_bootgateway.controllers;

import org.webserver.spring_bootgateway.models.PredictionLog;
import org.webserver.spring_bootgateway.repositories.PredictionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class GatewayController {

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private PredictionRepository predictionRepository;

    @Autowired
    private RestTemplate restTemplate;

    // The dynamic nametag! WireMock will override this during testing.
    @Value("${python.inference.url:http://python-inference-service:5000/predict}")
    private String pythonUrl;

    @PostMapping("/analyze")
    public ResponseEntity<?> analyzeText(@RequestBody Map<String, String> requestBody) {
        String text = requestBody.get("text");

        // 1. Validate the input
        if (text == null || text.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "The 'text' field is required."));
        }

        // 2. Check Cache
        String cachedResult = redisTemplate.opsForValue().get(text);
        if (cachedResult != null) {
            return ResponseEntity.ok(Map.of(
                    "gateway", "spring-boot-dispatcher",
                    "ai_results", Map.of("prediction", cachedResult),
                    "source", "REDIS_CACHE"));
        }

        // 3. Call Python (Inside a Try/Catch to protect the server!)
        try {
            Map aiResult = restTemplate.postForObject(pythonUrl, Map.of("text", text), Map.class);

            String prediction = aiResult.get("prediction").toString();
            Double confidence = (Double) aiResult.get("confidence");

            // 4. Save to DB and Cache
            predictionRepository.save(new PredictionLog(text, prediction, confidence));
            redisTemplate.opsForValue().set(text, prediction);

            return ResponseEntity.ok(Map.of(
                    "gateway", "spring-boot-dispatcher",
                    "ai_results", aiResult,
                    "source", "LIVE_INFERENCE"));

        } catch (Exception e) {
            // Safely catch the brick and return a 500 error gracefully!
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "AI inference service is currently unavailable."));
        }
    }
}