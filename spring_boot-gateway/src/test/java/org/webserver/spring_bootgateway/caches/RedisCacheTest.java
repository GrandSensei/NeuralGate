package org.webserver.spring_bootgateway.caches;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Redis cache tests using a real Redis container via Testcontainers.
 *
 * We're testing the cache behaviour directly — set, get, overwrite, TTL expiry.
 * This catches real Redis quirks that an in-memory mock would silently pass.
 */
@SpringBootTest
@Testcontainers
class RedisCacheTest {

    // Generic container for Redis since there's no dedicated Testcontainers Redis module
    @Container
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    // 1. Add the Postgres Container
    @Container
    static GenericContainer<?> postgres = new GenericContainer<>(DockerImageName.parse("postgres:15-alpine"))
            .withEnv("POSTGRES_USER", "postgres")
            .withEnv("POSTGRES_PASSWORD", "test")
            .withEnv("POSTGRES_DB", "postgres")
            .withExposedPorts(5432);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        // Keep your existing Redis config...
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");

        // 2. Add the Postgres config!
        registry.add("spring.datasource.url", () -> String.format("jdbc:postgresql://%s:%d/postgres", postgres.getHost(), postgres.getMappedPort(5432)));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "test");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
    }


    @Autowired
    private StringRedisTemplate redisTemplate;

    @BeforeEach
    void cleanUpRedis() {
        // Wipe all keys before each test to guarantee isolation
        redisTemplate.getConnectionFactory().getConnection().flushAll();
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 1: Basic cache write and read
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Should store and retrieve a prediction from Redis")
    void shouldStoreAndRetrievePrediction() {
        String key = "This movie was fantastic!";
        String value = "POSITIVE";

        redisTemplate.opsForValue().set(key, value);
        String retrieved = redisTemplate.opsForValue().get(key);

        assertThat(retrieved).isEqualTo("POSITIVE");
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 2: Cache miss returns null (not exception)
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Cache miss should return null for a key that was never set")
    void cacheMissShouldReturnNull() {
        String result = redisTemplate.opsForValue().get("text-that-was-never-analyzed");
        assertThat(result).isNull();
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 3: Overwriting an existing cached result
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Should overwrite cached result if the same text is stored again")
    void shouldOverwriteExistingCacheEntry() {
        String key = "Ambiguous sentence.";

        redisTemplate.opsForValue().set(key, "POSITIVE");
        assertThat(redisTemplate.opsForValue().get(key)).isEqualTo("POSITIVE");

        // Overwrite with a different result
        redisTemplate.opsForValue().set(key, "NEGATIVE");
        assertThat(redisTemplate.opsForValue().get(key)).isEqualTo("NEGATIVE");
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 4: Cache expiry (TTL)
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Cached entry should expire after its TTL elapses")
    void cachedEntryShouldExpireAfterTTL() throws InterruptedException {
        String key = "Short-lived cache entry.";
        String value = "POSITIVE";

        // Store with a 1-second TTL
        redisTemplate.opsForValue().set(key, value, Duration.ofSeconds(1));
        assertThat(redisTemplate.opsForValue().get(key)).isEqualTo("POSITIVE");

        // Wait for TTL to expire
        Thread.sleep(1500);

        // Entry should be gone
        assertThat(redisTemplate.opsForValue().get(key)).isNull();
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 5: Multiple independent keys don't interfere
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Multiple cache entries should remain isolated from each other")
    void multipleEntriesShouldRemainIsolated() {
        redisTemplate.opsForValue().set("I love this!", "POSITIVE");
        redisTemplate.opsForValue().set("I hate this!", "NEGATIVE");
        redisTemplate.opsForValue().set("It was okay.", "POSITIVE");

        assertThat(redisTemplate.opsForValue().get("I love this!")).isEqualTo("POSITIVE");
        assertThat(redisTemplate.opsForValue().get("I hate this!")).isEqualTo("NEGATIVE");
        assertThat(redisTemplate.opsForValue().get("It was okay.")).isEqualTo("POSITIVE");
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 6: Special characters and Unicode in keys
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Should handle special characters and Unicode in text keys")
    void shouldHandleSpecialCharactersInKeys() {
        String unicodeText = "这部电影很棒! 🎬 Très bien!";
        redisTemplate.opsForValue().set(unicodeText, "POSITIVE");

        assertThat(redisTemplate.opsForValue().get(unicodeText)).isEqualTo("POSITIVE");
    }
}