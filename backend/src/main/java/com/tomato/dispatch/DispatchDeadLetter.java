package com.tomato.dispatch;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * A dispatch event whose processing failed on every delivery attempt. Kept for
 * operator inspection instead of retrying forever; payload may be null when the
 * record body could not even be read back from the stream.
 */
@Entity
@Table(name = "dispatch_dead_letters")
public class DispatchDeadLetter {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_type")
    private String eventType;

    @Column(name = "aggregate_id")
    private UUID aggregateId;

    // Kept as text, not JSON: a dead letter must survive payloads that are not
    // valid JSON. length=4000 matches the VARCHAR(4000) column.
    @Column(length = 4000)
    private String payload;

    @Column(nullable = false)
    private String reason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    protected DispatchDeadLetter() {}

    public DispatchDeadLetter(String eventType, UUID aggregateId, String payload, String reason) {
        this.eventType = eventType;
        this.aggregateId = aggregateId;
        this.payload = payload;
        this.reason = reason.length() <= 500 ? reason : reason.substring(0, 500);
    }

    public Long getId() {
        return id;
    }

    public String getEventType() {
        return eventType;
    }

    public UUID getAggregateId() {
        return aggregateId;
    }

    public String getPayload() {
        return payload;
    }

    public String getReason() {
        return reason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
