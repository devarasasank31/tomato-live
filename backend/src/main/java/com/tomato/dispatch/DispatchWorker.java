package com.tomato.dispatch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.config.AppProperties;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Consumes dispatch events from the Redis Stream consumer group.
 *
 * <p>Delivery is at-least-once: a record is acknowledged only after handling
 * succeeded (or after it was dead-lettered). Failed records stay in the pending
 * entries list and are claimed back by {@link #reapOnce} once they have been idle
 * for the retry backoff; after {@code max-delivery-attempts} failed attempts the
 * record is moved to {@code dispatch_dead_letters} and acknowledged so it can never
 * block the group again.
 */
@Component
public class DispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);

    /** Records fetched per read; a batch this size keeps Redis round-trips cheap. */
    private static final long READ_BATCH = 25;

    private final StringRedisTemplate redis;
    private final AppProperties properties;
    private final DispatchService dispatchService;
    private final DispatchDeadLetterRepository deadLetterRepository;
    private final ObjectMapper objectMapper;

    /** Flipped off whenever the group/stream turns out to be missing, so the next
     * poll re-creates it instead of failing forever. */
    private volatile boolean groupReady;

    public DispatchWorker(StringRedisTemplate redis, AppProperties properties,
                          DispatchService dispatchService,
                          DispatchDeadLetterRepository deadLetterRepository,
                          ObjectMapper objectMapper) {
        this.redis = redis;
        this.properties = properties;
        this.dispatchService = dispatchService;
        this.deadLetterRepository = deadLetterRepository;
        this.objectMapper = objectMapper;
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.poll-timeout-ms:2000}")
    public void poll() {
        pollOnce(StreamReadOptions.empty()
                .count(READ_BATCH)
                .block(Duration.ofMillis(properties.dispatch().pollTimeoutMs())));
    }

    /**
     * Reads and handles one batch of pending-from-the-group records.
     *
     * @return the number of records acknowledged by this call
     */
    public int pollOnce(StreamReadOptions options) {
        if (!ensureGroup()) {
            return 0;
        }
        List<MapRecord<String, String, String>> records;
        try {
            records = redis.<String, String>opsForStream().read(
                    Consumer.from(properties.dispatch().consumerGroup(),
                            properties.dispatch().consumerName()),
                    options,
                    StreamOffset.create(DispatchRedisKeys.STREAM, ReadOffset.lastConsumed()));
        } catch (Exception ex) {
            groupReady = false;
            log.warn("dispatch stream read failed, will re-create group: {}", ex.getMessage());
            return 0;
        }
        int handled = 0;
        for (MapRecord<String, String, String> record : records) {
            // A fresh XREADGROUP delivery is delivery attempt 1.
            if (handle(record, 1)) {
                acknowledge(record.getId());
                handled++;
            }
        }
        return handled;
    }

    /**
     * Reclaims records that have been pending for at least {@code minIdleTime} and
     * re-processes them. Called on a timer with the configured retry backoff, and
     * directly from tests with {@link Duration#ZERO} to exercise redelivery without
     * waiting.
     *
     * @return the number of records resolved (handled or dead-lettered)
     */
    public int reapOnce(Duration minIdleTime, int limit) {
        if (!ensureGroup()) {
            return 0;
        }
        PendingMessages pending;
        try {
            pending = redis.opsForStream().pending(DispatchRedisKeys.STREAM,
                    properties.dispatch().consumerGroup(), Range.unbounded(), limit);
        } catch (Exception ex) {
            groupReady = false;
            return 0;
        }
        int resolved = 0;
        for (PendingMessage message : pending) {
            if (message.getElapsedTimeSinceLastDelivery().compareTo(minIdleTime) < 0) {
                continue;
            }
            long deliveries = message.getTotalDeliveryCount();
            List<MapRecord<String, String, String>> claimed;
            try {
                claimed = redis.<String, String>opsForStream().claim(DispatchRedisKeys.STREAM,
                        properties.dispatch().consumerGroup(),
                        properties.dispatch().consumerName(), minIdleTime, message.getId());
            } catch (Exception ex) {
                log.warn("claim failed for {}: {}", message.getIdAsString(), ex.getMessage());
                continue;
            }
            for (MapRecord<String, String, String> record : claimed) {
                if (record == null) {
                    continue; // claimed by another consumer in the meantime
                }
                // XCLAIM increments the delivery count, so the reclaimed attempt is
                // one past what the pending entry reported.
                if (handle(record, deliveries + 1)) {
                    acknowledge(record.getId());
                    resolved++;
                }
            }
        }
        return resolved;
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.retry-backoff-ms:2000}")
    public void reap() {
        reapOnce(Duration.ofMillis(properties.dispatch().retryBackoffMs()), 50);
    }

    // ---------------------------------------------------------------- handling

    private boolean handle(MapRecord<String, String, String> record, long deliveryCount) {
        try {
            String eventType = record.getValue().get("eventType");
            String rawPayload = record.getValue().get("payload");
            if (eventType == null || rawPayload == null) {
                throw new IllegalArgumentException("dispatch record is missing eventType/payload");
            }
            JsonNode payload = objectMapper.readTree(rawPayload);
            UUID orderId = UUID.fromString(payload.path("orderId").asText(""));
            int attempt = payload.path("attempt").asInt(0);
            switch (eventType) {
                case DispatchTypes.ORDER_READY_FOR_DISPATCH ->
                        dispatchService.dispatchReadyOrder(orderId, attempt);
                default -> throw new IllegalArgumentException(
                        "Unknown dispatch event type: " + eventType);
            }
            return true;
        } catch (Exception ex) {
            int maxAttempts = properties.dispatch().maxDeliveryAttempts();
            if (deliveryCount > maxAttempts) {
                try {
                    deadLetter(record, "processing failed after " + maxAttempts
                            + " attempts: " + ex.getMessage());
                    return true; // ack: the record is preserved in dispatch_dead_letters
                } catch (Exception dlqFailure) {
                    log.error("dead-lettering {} failed: {}", record.getId(),
                            dlqFailure.getMessage());
                    return false; // stay pending; retried again next cycle
                }
            }
            log.warn("dispatch event {} failed (attempt {}/{}): {}", record.getId(),
                    deliveryCount, maxAttempts, ex.getMessage());
            return false; // stay pending → reclaimed after the retry backoff
        }
    }

    private void deadLetter(MapRecord<String, String, String> record, String reason) {
        String eventType = record.getValue().get("eventType");
        String rawAggregate = record.getValue().get("aggregateId");
        UUID aggregateId = null;
        if (rawAggregate != null) {
            try {
                aggregateId = UUID.fromString(rawAggregate);
            } catch (IllegalArgumentException ignored) {
                // poison records may carry garbage; keep the row without an aggregate
            }
        }
        deadLetterRepository.save(new DispatchDeadLetter(eventType, aggregateId,
                record.getValue().get("payload"), reason));
        log.error("dispatch event {} dead-lettered: {}", record.getId(), reason);
    }

    private void acknowledge(RecordId id) {
        redis.opsForStream().acknowledge(DispatchRedisKeys.STREAM,
                properties.dispatch().consumerGroup(), id);
    }

    /** Walks the cause chain: Redis errors are often wrapped by translation. */
    private static String rootMessage(Throwable ex) {
        StringBuilder seen = new StringBuilder();
        Throwable current = ex;
        while (current != null) {
            if (current.getMessage() != null) {
                seen.append(current.getMessage()).append(" | ");
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return seen.toString();
    }

    /** Package-private so tests can exercise the cold-start group attachment. */
    boolean ensureGroup() {
        if (groupReady) {
            return true;
        }
        try {
            // Start at the beginning of the stream: events published before the group
            // existed (e.g. while the worker was down) must still be consumed.
            redis.opsForStream().createGroup(DispatchRedisKeys.STREAM, ReadOffset.from("0"),
                    properties.dispatch().consumerGroup());
            groupReady = true;
        } catch (Exception ex) {
            String message = rootMessage(ex);
            if (message.contains("BUSYGROUP")) {
                groupReady = true;
            } else if (message.contains("no such key")) {
                // The stream does not exist yet; retried on the next poll.
            } else {
                log.warn("dispatch group ensure failed: {}", message);
            }
        }
        return groupReady;
    }
}
