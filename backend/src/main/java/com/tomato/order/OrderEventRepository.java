package com.tomato.order;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderEventRepository extends JpaRepository<OrderEvent, Long> {

    List<OrderEvent> findByOrderIdOrderByOccurredAtAsc(UUID orderId);

    /** For idempotent writers: history entries that may only ever exist once. */
    boolean existsByOrderIdAndEventType(UUID orderId, OrderEvent.Type eventType);
}
