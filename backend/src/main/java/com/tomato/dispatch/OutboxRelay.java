package com.tomato.dispatch;

import com.tomato.config.AppProperties;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Publishes due outbox rows to the dispatch Redis Stream and marks them published.
 *
 * <p>Publish-then-mark is deliberately not atomic: a crash in between re-publishes
 * the event on the next tick, which is safe because dispatch handling is idempotent
 * (at-least-once). The inverse ordering — marking first — would risk losing events.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    /** Bounds the stream: consumers keep up within seconds, old entries are noise. */
    private static final long STREAM_MAXLEN = 10_000;

    private final DispatchOutboxRepository outboxRepository;
    private final StringRedisTemplate redis;
    private final AppProperties properties;

    public OutboxRelay(DispatchOutboxRepository outboxRepository, StringRedisTemplate redis,
                       AppProperties properties) {
        this.outboxRepository = outboxRepository;
        this.redis = redis;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.outbox-poll-ms:500}")
    public void relay() {
        drainOnce();
    }

    /**
     * Publishes one batch of due rows. Each repository call runs in its own
     * transaction; a failure mid-batch leaves the rest unpublished for the next
     * tick and may re-publish already-sent rows (handled by the consumer).
     *
     * @return the number of rows published by this call
     */
    public int drainOnce() {
        List<DispatchOutbox> due = outboxRepository.findDue(Instant.now(),
                properties.dispatch().outboxBatchSize());
        for (DispatchOutbox row : due) {
            try {
                redis.<String, String>opsForStream().add(DispatchRedisKeys.STREAM, Map.of(
                        "eventType", row.getEventType(),
                        "aggregateId", row.getAggregateId().toString(),
                        "payload", row.getPayload()));
                row.markPublished();
                outboxRepository.save(row);
            } catch (Exception ex) {
                // Leave this row unpublished; the next tick retries it. Rows already
                // published above stay published — duplicates are consumer-safe.
                log.warn("outbox publish failed for row {}: {}", row.getId(),
                        ex.getMessage());
                break;
            }
        }
        if (!due.isEmpty()) {
            redis.opsForStream().trim(DispatchRedisKeys.STREAM, STREAM_MAXLEN);
        }
        return due.size();
    }
}
