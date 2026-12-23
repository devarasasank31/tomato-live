package com.tomato.eta;

import com.tomato.config.AppProperties;
import com.tomato.order.Order;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import com.tomato.rider.RiderRedisKeys;
import com.tomato.rider.RiderRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Computes the remaining delivery ETA from live geometry, not from guesswork.
 *
 * <p>Distance is haversine straight line scaled by {@link #ROAD_DISTANCE_FACTOR} (road
 * networks are longer than the crow flies) divided by the configured average speed, with
 * the configured minimum-remaining floor applied. Before pickup the estimate covers the
 * rider's leg to the restaurant plus the restaurant → destination leg; after pickup only
 * the rider → destination leg remains. The rider position comes from the Redis GEO set
 * (the live position the dispatch pipeline also uses), falling back to the last
 * persisted database coordinates.
 */
@Service
public class EtaService {

    /** Straight-line to road-distance ratio; typical urban detour factor. */
    static final double ROAD_DISTANCE_FACTOR = 1.3;

    private final AppProperties properties;
    private final StringRedisTemplate redis;
    private final RiderRepository riderRepository;
    private final OrderRepository orderRepository;

    public EtaService(AppProperties properties, StringRedisTemplate redis,
                      RiderRepository riderRepository, OrderRepository orderRepository) {
        this.properties = properties;
        this.redis = redis;
        this.riderRepository = riderRepository;
        this.orderRepository = orderRepository;
    }

    /**
     * Full recompute that always persists. Used on order transitions and rider
     * assignment, where the status change itself justifies a fresh write.
     */
    @Transactional
    public EtaEstimate refresh(Order order) {
        EtaEstimate estimate = compute(order, riderPosition(order.getAssignedRiderId()));
        order.updateEta(estimate.etaSeconds(), estimate.distanceMeters());
        return new EtaEstimate(estimate.etaSeconds(), estimate.distanceMeters(),
                estimate.phase(), true);
    }

    /**
     * Recompute for a fresh rider ping. The order row is reloaded inside this
     * transaction and the row is only written when the remaining distance moved
     * by more than {@code stale-threshold-meters} — constant pings from a waiting
     * rider must not turn into constant database writes.
     *
     * <p>REQUIRES_NEW is load-bearing: the primary caller is the AFTER_COMMIT
     * tracking listener, whose synchronization phase still has the finished
     * outer transaction's resources bound. A default REQUIRED call would join
     * that already-committed transaction and its write would never flush.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public EtaEstimate refreshOnPing(UUID orderId, double riderLat, double riderLng) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> com.tomato.common.ApiException.notFound("Order not found"));
        EtaEstimate estimate = compute(order, new double[]{riderLat, riderLng});
        Long stored = order.getEtaDistanceMeters();
        boolean worthWriting = stored == null
                || Math.abs(stored - estimate.distanceMeters())
                        > properties.eta().staleThresholdMeters();
        if (worthWriting) {
            order.updateEta(estimate.etaSeconds(), estimate.distanceMeters());
        }
        return new EtaEstimate(estimate.etaSeconds(), estimate.distanceMeters(),
                estimate.phase(), worthWriting);
    }

    private EtaEstimate compute(Order order, double[] riderPosition) {
        if (order.getStatus() == OrderStatus.DELIVERED) {
            return new EtaEstimate(0, order.getEtaDistanceMeters(), "DELIVERED", false);
        }
        if (order.getStatus() == OrderStatus.CANCELLED) {
            return new EtaEstimate(null, order.getEtaDistanceMeters(), "CANCELLED", false);
        }

        double straightMeters;
        String phase;
        if (order.getStatus() == OrderStatus.PICKED_UP) {
            phase = "TO_DESTINATION";
            straightMeters = riderPosition != null
                    ? Geo.haversineMeters(riderPosition[0], riderPosition[1],
                            order.getDestinationLat(), order.getDestinationLng())
                    : Geo.haversineMeters(order.getRestaurant().getLat(),
                            order.getRestaurant().getLng(),
                            order.getDestinationLat(), order.getDestinationLng());
        } else if (order.getAssignedRiderId() != null) {
            phase = "TO_PICKUP";
            straightMeters = 0;
            if (riderPosition != null) {
                straightMeters += Geo.haversineMeters(riderPosition[0], riderPosition[1],
                        order.getRestaurant().getLat(), order.getRestaurant().getLng());
            }
            straightMeters += Geo.haversineMeters(order.getRestaurant().getLat(),
                    order.getRestaurant().getLng(),
                    order.getDestinationLat(), order.getDestinationLng());
        } else {
            phase = "PROVISIONAL";
            straightMeters = Geo.haversineMeters(order.getRestaurant().getLat(),
                    order.getRestaurant().getLng(),
                    order.getDestinationLat(), order.getDestinationLng());
        }

        double roadMeters = straightMeters * ROAD_DISTANCE_FACTOR;
        double speedMetersPerSecond = properties.eta().averageSpeedKmh() / 3.6;
        long seconds = Math.round(roadMeters / speedMetersPerSecond);
        seconds = Math.max(seconds, properties.eta().minRemainingSeconds());
        return new EtaEstimate((int) seconds, Math.round(roadMeters), phase, false);
    }

    /** Live rider position: Redis GEO first, last persisted database row as fallback. */
    private double[] riderPosition(java.util.UUID riderId) {
        if (riderId == null) {
            return null;
        }
        List<Point> points = redis.opsForGeo().position(RiderRedisKeys.GEO,
                riderId.toString());
        if (points != null && !points.isEmpty() && points.get(0) != null) {
            Point point = points.get(0);
            return new double[]{point.getY(), point.getX()};
        }
        return riderRepository.findById(riderId)
                .filter(rider -> rider.getLastLat() != null && rider.getLastLng() != null)
                .map(rider -> new double[]{rider.getLastLat(), rider.getLastLng()})
                .orElse(null);
    }
}
