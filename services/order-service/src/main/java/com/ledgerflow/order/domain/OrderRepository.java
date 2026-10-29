package com.ledgerflow.order.domain;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> lockById(UUID id);

    List<Order> findByCustomerIdOrderByCreatedAtDesc(String customerId, Pageable page);

    List<Order> findAllByOrderByCreatedAtDesc(Pageable page);

    @Query("select o.status, count(o) from Order o group by o.status")
    List<Object[]> countByStatus();
}
