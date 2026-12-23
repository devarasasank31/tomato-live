package com.tomato.order;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

/** API shapes for orders. Amounts are integer minor units (cents). */
public class OrderViews {

    private OrderViews() {}

    public record ItemView(String name, long unitPrice, int quantity, long lineTotal) {}

    public record DestinationView(double lat, double lng, String address) {}

    public record EventView(String type, String fromStatus, String toStatus, String actorRole,
                            String message, Instant occurredAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OrderView(
            String id,
            String status,
            long total,
            String currency,
            long subtotal,
            long deliveryFee,
            String paymentStatus,
            String restaurantId,
            String restaurantName,
            String destinationAddress,
            double destinationLat,
            double destinationLng,
            List<ItemView> items,
            Integer etaSeconds,
            Long etaDistanceMeters,
            String assignedRiderId,
            String cancelReason,
            Instant placedAt,
            Instant acceptedAt,
            Instant readyAt,
            Instant pickedUpAt,
            Instant deliveredAt,
            Instant cancelledAt,
            List<EventView> events) {}
}
