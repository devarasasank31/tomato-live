package com.tomato.tracking;

import com.tomato.order.OrderStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Application events emitted by the mutating services inside their transaction and
 * delivered to SSE subscribers after the commit. Payloads double as the wire format
 * of the tracking stream, so what a subscriber sees is exactly what changed.
 */
public final class TrackingEvents {

    private TrackingEvents() {}

    /** An order moved through the state machine; carries the ETA as committed. */
    public record OrderStatusChanged(UUID orderId, OrderStatus status, UUID assignedRiderId,
                                     Integer etaSeconds, Long etaDistanceMeters,
                                     Instant at) {}

    /** A rider accepted a dispatch offer and is now responsible for the order. */
    public record RiderAssigned(UUID orderId, UUID riderId, Integer etaSeconds,
                                Long etaDistanceMeters, Instant at) {}

    /** A rider reported a new position; the listener fans it out per active order. */
    public record RiderMoved(UUID riderId, double lat, double lng, Instant at) {}

    /** The "rider" stream event: live position plus the recomputed ETA. */
    public record RiderPosition(UUID orderId, UUID riderId, double lat, double lng,
                                Integer etaSeconds, Long etaDistanceMeters, String phase,
                                Instant at) {}
}
