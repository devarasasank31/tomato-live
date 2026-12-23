package com.tomato.payment;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WebhookEventRepository extends JpaRepository<WebhookEvent, String> {

    boolean existsByOrderIdAndEventTypeAndProcessedAtIsNotNull(UUID orderId, String eventType);
}
