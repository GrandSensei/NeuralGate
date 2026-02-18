package org.webserver.spring_bootgateway.repositories;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.webserver.spring_bootgateway.models.PredictionLog;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PostgreSQL persistence tests using Testcontainers.
 *
 * @DataJpaTest loads ONLY the JPA layer (no web, no Redis, no Python).
 * @Testcontainers spins up a REAL PostgreSQL Docker container for each test run.
 *
 * This means you're testing against the actual database engine — not H2 in-memory.
 * This catches real-world issues like SQL type mismatches that H2 would silently ignore.
 */
@DataJpaTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE) // Don't replace with H2 — use our real PG container
class PredictionRepositoryTest {

    // Testcontainers spins this up as a real Docker container
    // The 'static' keyword means one container is shared across all tests in this class (faster)
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("neuralgate_test")
            .withUsername("test_user")
            .withPassword("test_password");

    // Dynamically inject the container's random port into Spring's datasource config
    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private PredictionRepository predictionRepository;

    // ─────────────────────────────────────────────────────────────
    // TEST 1: Basic save and retrieve
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Should save a PredictionLog and retrieve it by ID")
    void shouldSavePredictionLogAndRetrieveById() {
        // ARRANGE
        PredictionLog log = new PredictionLog("This is a great day!", "POSITIVE", 0.9987);

        // ACT
        PredictionLog saved = predictionRepository.save(log);
        Optional<PredictionLog> retrieved = predictionRepository.findById(saved.getId());

        // ASSERT
        assertThat(retrieved).isPresent();
        assertThat(retrieved.get().getText()).isEqualTo("This is a great day!");
        assertThat(retrieved.get().getPrediction()).isEqualTo("POSITIVE");
        assertThat(retrieved.get().getConfidence()).isEqualTo(0.9987);
        assertThat(retrieved.get().getCreatedAt()).isNotNull(); // Timestamp auto-set
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 2: Auto-incrementing ID
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Should auto-generate unique IDs for each saved prediction")
    void shouldAutoGenerateUniqueIds() {
        PredictionLog log1 = new PredictionLog("Great product!", "POSITIVE", 0.99);
        PredictionLog log2 = new PredictionLog("Worst experience ever.", "NEGATIVE", 0.97);

        PredictionLog saved1 = predictionRepository.save(log1);
        PredictionLog saved2 = predictionRepository.save(log2);

        assertThat(saved1.getId()).isNotNull();
        assertThat(saved2.getId()).isNotNull();
        assertThat(saved1.getId()).isNotEqualTo(saved2.getId());
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 3: Find all predictions
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Should retrieve all saved predictions from the database")
    void shouldRetrieveAllPredictions() {
        predictionRepository.save(new PredictionLog("Sentence one.", "POSITIVE", 0.95));
        predictionRepository.save(new PredictionLog("Sentence two.", "NEGATIVE", 0.88));
        predictionRepository.save(new PredictionLog("Sentence three.", "POSITIVE", 0.91));

        List<PredictionLog> all = predictionRepository.findAll();

        assertThat(all).hasSize(3);
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 4: Long text persistence (the TEXT column type handles this)
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Should persist long text without truncation due to TEXT column type")
    void shouldPersistLongText() {
        String longText = "This is a very long piece of text that might cause issues in a VARCHAR column "
                + "but should be fine because the PredictionLog entity uses @Column(columnDefinition = \"TEXT\") "
                + "which maps to PostgreSQL's unlimited TEXT type. "
                + "We are verifying that no truncation occurs here.";

        PredictionLog saved = predictionRepository.save(new PredictionLog(longText, "POSITIVE", 0.76));
        PredictionLog retrieved = predictionRepository.findById(saved.getId()).orElseThrow();

        assertThat(retrieved.getText()).isEqualTo(longText);
    }

    // ─────────────────────────────────────────────────────────────
    // TEST 5: Confidence boundary values
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("Should correctly store confidence values at boundaries (0.0 and 1.0)")
    void shouldStoreConfidenceBoundaryValues() {
        PredictionLog lowConfidence = predictionRepository.save(
                new PredictionLog("Ambiguous text", "POSITIVE", 0.0001));
        PredictionLog highConfidence = predictionRepository.save(
                new PredictionLog("Absolutely amazing!", "POSITIVE", 1.0));

        assertThat(predictionRepository.findById(lowConfidence.getId()).get().getConfidence())
                .isEqualTo(0.0001);
        assertThat(predictionRepository.findById(highConfidence.getId()).get().getConfidence())
                .isEqualTo(1.0);
    }
}