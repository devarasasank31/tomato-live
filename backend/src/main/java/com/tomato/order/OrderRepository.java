package com.tomato.order;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    /** Locks the order row for the duration of the calling transaction. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") UUID id);

    List<Order> findByCustomerIdOrderByCreatedAtDesc(UUID customerId);

    List<Order> findByRestaurant_IdOrderByCreatedAtDesc(UUID restaurantId);

    List<Order> findByAssignedRiderIdOrderByCreatedAtDesc(UUID riderId);

    List<Order> findByStatusOrderByCreatedAtDesc(OrderStatus status);

    List<Order> findTop100ByOrderByCreatedAtDesc();
}
