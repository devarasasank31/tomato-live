package com.tomato.order;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Append-only history of meaningful order transitions and system events. */
@Entity
@Table(name = "order_events")
public class OrderEvent {

    public enum Type {
        PLACED, PAYMENT_SUCCEEDED, PAYMENT_FAILED, ACCEPTED, READY, PICKED_UP, DELIVERED,
        CANCELLED, RIDER_ASSIGNED, DISPATCH_STARTED, DISPATCH_FAILED, OFFER_CREATED,
        OFFER_EXPIRED, OFFER_REJECTED, ETA_UPDATED, DELAY_CLASSIFIED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false)
    private Type eventType;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status")
    private OrderStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status")
    private OrderStatus toStatus;

    @Column(name = "actor_role")
    private String actorRole;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column
    private String message;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column
    private String payload;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt = Instant.now();

    protected OrderEvent() {}

    public OrderEvent(UUID orderId, Type eventType, OrderStatus fromStatus, OrderStatus toStatus,
                      String actorRole, UUID actorId, String message) {
        this.orderId = orderId;
        this.eventType = eventType;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.actorRole = actorRole;
        this.actorId = actorId;
        this.message = message;
    }

    public Long getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public Type getEventType() {
        return eventType;
    }

    public OrderStatus getFromStatus() {
        return fromStatus;
    }

    public OrderStatus getToStatus() {
        return toStatus;
    }

    public String getActorRole() {
        return actorRole;
    }

    public UUID getActorId() {
        return actorId;
    }

    public String getMessage() {
        return message;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }
}
