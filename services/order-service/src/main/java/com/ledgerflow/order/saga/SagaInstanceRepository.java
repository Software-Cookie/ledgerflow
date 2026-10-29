package com.ledgerflow.order.saga;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SagaInstanceRepository extends JpaRepository<SagaInstance, UUID> {

    /** Every reply for a saga is processed under this row lock: replies for one saga never interleave. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SagaInstance s where s.id = :id")
    Optional<SagaInstance> lockById(UUID id);

    Optional<SagaInstance> findByAggregateIdAndType(String aggregateId, String type);

    List<SagaInstance> findByAggregateIdOrderByCreatedAt(String aggregateId);

    /**
     * Due sagas, locked with SKIP LOCKED: several order-service replicas can run the timeout scheduler at once and
     * each saga is handled by exactly one of them (a saga busy processing a reply is simply skipped this round).
     */
    @Query(value = """
            SELECT * FROM saga_instance
            WHERE state IN ('RUNNING', 'COMPENSATING') AND deadline_at <= :now
            ORDER BY deadline_at LIMIT :limit FOR UPDATE SKIP LOCKED""", nativeQuery = true)
    List<SagaInstance> lockDue(Instant now, int limit);

    @Query("select s.state, count(s) from SagaInstance s group by s.state")
    List<Object[]> countByState();
}
