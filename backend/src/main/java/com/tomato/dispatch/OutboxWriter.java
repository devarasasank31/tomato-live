package com.tomato.dispatch;

import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Appends outbox rows inside the caller's transaction. The row commits atomically
 * with the order change that produced it, so PostgreSQL is the single source of
 * truth: no event can be lost between the state change and its publication.
 */
@Component
public class OutboxWriter {

    private final DispatchOutboxRepository outboxRepository;

    public OutboxWriter(DispatchOutboxRepository outboxRepository) {
        this.outboxRepository = outboxRepository;
    }

    /**
     * @param availableAt earliest publish time; use {@code now} for immediate
     *                     dispatch and {@code now + backoff} for delayed retries
     */
    public void append(String eventType, UUID aggregateId, String payload, Instant availableAt) {
        outboxRepository.save(new DispatchOutbox(eventType, aggregateId, payload, availableAt));
    }
}
