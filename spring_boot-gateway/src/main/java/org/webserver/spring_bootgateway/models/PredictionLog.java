package org.webserver.spring_bootgateway.models;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "prediction_logs") // This creates a table named 'prediction_logs' in Postgres
public class PredictionLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id; // Auto-incrementing receipt number

    @Column(columnDefinition = "TEXT")
    private String text; // The original sentence

    private String prediction; // POSITIVE or NEGATIVE
    private Double confidence; // How sure the AI was
    private LocalDateTime createdAt = LocalDateTime.now(); // The exact time it happened

    // Empty constructor required by Spring Boot
    public PredictionLog() {}

    // Constructor to make saving easier
    public PredictionLog(String text, String prediction, Double confidence) {
        this.text = text;
        this.prediction = prediction;
        this.confidence = confidence;
    }

    // Getters and Setters (Standard Java boilerplate)
    public Long getId() { return id; }
    public String getText() { return text; }
    public String getPrediction() { return prediction; }
    public Double getConfidence() { return confidence; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}