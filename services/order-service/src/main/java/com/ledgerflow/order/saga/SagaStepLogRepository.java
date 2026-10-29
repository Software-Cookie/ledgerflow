package com.ledgerflow.order.saga;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface SagaStepLogRepository extends JpaRepository<SagaStepLog, Long> {
    List<SagaStepLog> findBySagaIdOrderById(UUID sagaId);
}
