package com.tomato.dispatch;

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

/**
 * An offer of a ready order to a specific rider. The row is created by the dispatch
 * worker, answered by the rider (accept/reject) or expired by the sweep; a partial
 * unique index guarantees at most one PENDING offer per order at any time.
 */
@Entity
@Table(name = "rider_offers")
public class RiderOffer {

    public enum Status { PENDING, ACCEPTED, EXPIRED, REJECTED, CANCELLED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "rider_id", nullable = false)
    private UUID riderId;

    /** One-based dispatch round that produced this offer; bounds total retry loops. */
    @Column(nullable = false)
    private int attempt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status = Status.PENDING;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "responded_at")
    private Instant respondedAt;

    protected RiderOffer() {}

    public RiderOffer(UUID orderId, UUID riderId, int attempt, Instant expiresAt) {
        this.orderId = orderId;
        this.riderId = riderId;
        this.attempt = attempt;
        this.expiresAt = expiresAt;
    }

    public void accept(Instant at) {
        this.status = Status.ACCEPTED;
        this.respondedAt = at;
    }

    public void reject(Instant at) {
        this.status = Status.REJECTED;
        this.respondedAt = at;
    }

    public void expire(Instant at) {
        this.status = Status.EXPIRED;
        this.respondedAt = at;
    }

    public void cancel(Instant at) {
        this.status = Status.CANCELLED;
        this.respondedAt = at;
    }

    public boolean isExpiredAt(Instant at) {
        return !expiresAt.isAfter(at);
    }

    public Long getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public UUID getRiderId() {
        return riderId;
    }

    public int getAttempt() {
        return attempt;
    }

    public Status getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getRespondedAt() {
        return respondedAt;
    }
}
