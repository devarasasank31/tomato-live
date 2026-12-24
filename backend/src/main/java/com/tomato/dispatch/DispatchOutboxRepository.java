package com.tomato.dispatch;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DispatchOutboxRepository extends JpaRepository<DispatchOutbox, Long> {

    /**
     * Rows the relay may publish right now: not yet published and past their
     * {@code available_at} (which encodes retry backoff), oldest first.
     */
    @Query(value = """
            SELECT * FROM dispatch_outbox
             WHERE published_at IS NULL
               AND available_at <= :now
             ORDER BY id
             LIMIT :batch
            """, nativeQuery = true)
    List<DispatchOutbox> findDue(@Param("now") Instant now, @Param("batch") int batch);

    long countByAggregateId(UUID aggregateId);

    long countByAggregateIdAndPublishedAtIsNull(UUID aggregateId);

    /**
     * Whether this order already has a dispatch outbox row for the given round.
     * Rows are never deleted, so this doubles as "this round was already queued"
     * and keeps the no-rider retry append idempotent under at-least-once
     * delivery — duplicated retry rows would double every round and grow into an
     * exponential dispatch storm.
     */
    @Query(value = """
            SELECT EXISTS (
                SELECT 1 FROM dispatch_outbox
                 WHERE aggregate_id = :aggregateId
                   AND event_type = :eventType
                   AND (payload ->> 'attempt')::int = :attempt
            )
            """, nativeQuery = true)
    boolean existsDispatchAttempt(@Param("aggregateId") UUID aggregateId,
                                  @Param("eventType") String eventType,
                                  @Param("attempt") int attempt);

    long countByPublishedAtIsNull();

    List<DispatchOutbox> findByAggregateIdOrderByCreatedAtAsc(UUID aggregateId);
}
