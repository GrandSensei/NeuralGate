package org.webserver.spring_bootgateway.controllers;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;  // NEW in Spring Boot 4 — replaces @MockBean
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestTemplate;
import org.webserver.spring_bootgateway.repositories.PredictionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Unit tests for GatewayController.
 *
 * Uses @WebMvcTest so only the web layer is loaded — no real DB or Redis.
 * All external dependencies are replaced with Mockito mocks.
 *
 * NOTE: Spring Boot 4.x removed @MockBean (from spring-boot-test).
 *       The replacement is @MockitoBean from spring-framework's test package.
 *       It works identically — just a different import.
 */
@WebMvcTest(GatewayController.class)
class GatewayControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private PredictionRepository predictionRepository;

    @MockitoBean
    private StringRedisTemplate redisTemplate;


    @MockitoBean
    private RestTemplate restTemplate;

    private ValueOperations<String, String> valueOperations;

    @BeforeEach
    void setUp() {
        valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 1: Cache HIT — should return instantly without calling Python
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Cache HIT: should return cached result and never call Python inference")
    void whenCacheHit_shouldReturnCachedResultWithoutCallingPython() throws Exception {
        String inputText = "This movie was amazing!";
        when(valueOperations.get(inputText)).thenReturn("POSITIVE");

        mockMvc.perform(post("/api/v1/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("text", inputText))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("REDIS_CACHE"))
                .andExpect(jsonPath("$.ai_results.prediction").value("POSITIVE"));
        // Python and DB should never be touched on a cache hit
        verifyNoInteractions(restTemplate);
        verifyNoInteractions(predictionRepository);
    }


    // TEST 2: Cache MISS — should call Python, save to DB, update cache
    // ────────────────────────
    @Test
    @DisplayName("Cache MISS: should call Python, persist result, and update cache")
    void whenCacheMiss_shouldCallPythonAndPersistResult() throws Exception {
        String inputText = "The service was terrible.";
        when(valueOperations.get(inputText)).thenReturn(null);

        Map<String, Object> mockAiResponse = Map.of(
                "text", inputText,
                "prediction", "NEGATIVE",
                "confidence", 0.9981,
                "processed_by", "python-pod-abc123"
        );
        when(restTemplate.postForObject(anyString(), any(), eq(Map.class)))
                .thenReturn(mockAiResponse);

        mockMvc.perform(post("/api/v1/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("text", inputText))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("LIVE_INFERENCE"))
                .andExpect(jsonPath("$.gateway").value("spring-boot-dispatcher"))
                .andExpect(jsonPath("$.ai_results.prediction").value("NEGATIVE"));

        verify(predictionRepository, times(1)).save(any());
        verify(valueOperations, times(1)).set(eq(inputText), eq("NEGATIVE"));
    }

    // ─────────────────────────────────
    // TEST 3: Missing request body field
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Bad request: should return 4xx when 'text' field is missing")
    void whenTextFieldMissing_shouldReturnBadRequest() throws Exception {
        mockMvc.perform(post("/api/v1/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().is4xxClientError());
    }

    // TEST 4: Python service is down — should propagate the error

    @Test
    @DisplayName("Python down: should return 5xx when inference service is unavailable")
    void whenPythonServiceDown_shouldReturnServerError() throws Exception {
        String inputText = "Testing when Python is down.";
        when(valueOperations.get(inputText)).thenReturn(null);

        when(restTemplate.postForObject(anyString(), any(), eq(Map.class)))
                .thenThrow(new RuntimeException("Connection refused: python-inference-service:5000"));

        mockMvc.perform(post("/api/v1/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("text", inputText))))
                .andExpect(status().is5xxServerError());
    }
}