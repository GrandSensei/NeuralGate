package org.webserver.spring_bootgateway.repositories;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.webserver.spring_bootgateway.models.PredictionLog;

@Repository
public interface PredictionRepository extends JpaRepository<PredictionLog, Long> {
}
