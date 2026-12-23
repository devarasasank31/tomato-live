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

    long countByPublishedAtIsNull();

    List<DispatchOutbox> findByAggregateIdOrderByCreatedAtAsc(UUID aggregateId);
}
