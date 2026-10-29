package com.ledgerflow.payment.domain;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    Optional<Payment> findByOrderId(UUID orderId);

    /** Row lock: webhook, reconciler and saga command for one payment never interleave. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.orderId = :orderId")
    Optional<Payment> lockByOrderId(UUID orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.providerChargeId = :chargeId")
    Optional<Payment> lockByChargeId(String chargeId);

    List<Payment> findByStatusAndUpdatedAtBefore(Payment.Status status, Instant before);

    List<Payment> findBySource(Payment.Source source);

    List<Payment> findAllByOrderByCreatedAtDesc(Pageable page);
}
