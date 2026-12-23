package com.tomato.tracking;

import com.tomato.eta.EtaEstimate;
import com.tomato.eta.EtaService;
import com.tomato.order.Order;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Turns committed domain events into SSE frames.
 *
 * <p>Listeners run AFTER_COMMIT, so a subscriber can never observe a state that the
 * database then rolled back. Rider movement additionally recomputes each active
 * order's ETA through the throttled ping path, keeping the stored estimate honest
 * even when nobody is watching the stream.
 */
@Component
public class TrackingListener {

    private static final List<OrderStatus> ACTIVE_WITH_RIDER = List.of(
            OrderStatus.ACCEPTED, OrderStatus.READY, OrderStatus.PICKED_UP);

    private final OrderTrackingHub hub;
    private final OrderRepository orderRepository;
    private final EtaService etaService;

    public TrackingListener(OrderTrackingHub hub, OrderRepository orderRepository,
                            EtaService etaService) {
        this.hub = hub;
        this.orderRepository = orderRepository;
        this.etaService = etaService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onStatusChanged(TrackingEvents.OrderStatusChanged event) {
        hub.send(event.orderId(), "status", event);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRiderAssigned(TrackingEvents.RiderAssigned event) {
        hub.send(event.orderId(), "assigned", event);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRiderMoved(TrackingEvents.RiderMoved event) {
        // Indexed lookup of this rider's live orders; the write inside
        // refreshOnPing is throttled by the stale-distance window.
        List<Order> activeOrders = orderRepository.findByAssignedRiderIdAndStatusIn(
                event.riderId(), ACTIVE_WITH_RIDER);
        for (Order order : activeOrders) {
            EtaEstimate eta = etaService.refreshOnPing(order.getId(), event.lat(),
                    event.lng());
            hub.send(order.getId(), "rider", new TrackingEvents.RiderPosition(
                    order.getId(), event.riderId(), event.lat(), event.lng(),
                    eta.etaSeconds(), eta.distanceMeters(), eta.phase(), event.at()));
        }
    }
}
