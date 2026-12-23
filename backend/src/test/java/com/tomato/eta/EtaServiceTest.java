package com.tomato.eta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.config.AppProperties;
import com.tomato.order.Order;
import com.tomato.order.OrderRepository;
import com.tomato.order.OrderStatus;
import com.tomato.rider.Rider;
import com.tomato.rider.RiderRedisKeys;
import com.tomato.rider.RiderRepository;
import com.tomato.restaurant.Restaurant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Pure calculation tests for the ETA engine: geometry, phase selection, the
 * minimum-remaining floor and the stale-distance write throttle. Database and
 * Redis are mocked; every number asserted here is derived from the configured
 * speed and the haversine distance, not from recorded magic values.
 */
class EtaServiceTest {

    private static final double RESTO_LAT = 12.9716;
    private static final double RESTO_LNG = 77.5946;
    private static final double DEST_LAT = 12.9352;
    private static final double DEST_LNG = 77.6245;

    private GeoOperations<String, String> geo;
    private RiderRepository riderRepository;
    private OrderRepository orderRepository;
    private EtaService service;
    private UUID lastOrderId;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        geo = mock(GeoOperations.class);
        when(redis.<String, String>opsForGeo()).thenReturn(geo);
        riderRepository = mock(RiderRepository.class);
        when(riderRepository.findById(any())).thenReturn(Optional.empty());
        orderRepository = mock(OrderRepository.class);
        // 18 km/h = 5 m/s, 75 m stale threshold, 60 s floor — the shipped defaults.
        AppProperties properties = new AppProperties(null, null, null, null,
                new AppProperties.Eta(18, 75, 60), null, null, null, null);
        service = new EtaService(properties, redis, riderRepository, orderRepository);
    }

    // ---------------------------------------------------------------- geometry

    @Test
    void haversineMatchesTheKnownStraightLineDistance() {
        double meters = Geo.haversineMeters(RESTO_LAT, RESTO_LNG, DEST_LAT, DEST_LNG);
        // ~0.036° latitude + ~0.030° longitude at 12.9° north ≈ 5.18 km.
        assertThat(meters).isBetween(5_000.0, 5_400.0);
    }

    // ---------------------------------------------------------------- phases

    @Test
    void provisionalEtaCoversRestaurantToDestinationRoadDistance() {
        Order order = order(OrderStatus.ACCEPTED, null, null);
        EtaEstimate estimate = service.refresh(order);

        assertThat(estimate.phase()).isEqualTo("PROVISIONAL");
        // 5.18 km straight line × 1.3 road factor ≈ 6.74 km.
        assertThat(estimate.distanceMeters()).isBetween(6_600L, 6_900L);
        // 6.74 km at 5 m/s ≈ 1348 s, above the 60 s floor.
        assertThat(estimate.etaSeconds()).isBetween(1_300, 1_400);
        assertThat(estimate.persisted()).isTrue();
        verify(order).updateEta(estimate.etaSeconds(), estimate.distanceMeters());
    }

    @Test
    void assignedRiderAddsTheRiderToRestaurantLeg() {
        UUID riderId = UUID.randomUUID();
        Order order = order(OrderStatus.READY, riderId, null);
        // Rider waits 0.01° latitude (~1.1 km) north of the restaurant.
        when(geo.position(RiderRedisKeys.GEO, riderId.toString()))
                .thenReturn(List.of(new Point(RESTO_LNG, RESTO_LAT + 0.01)));

        EtaEstimate estimate = service.refresh(order);

        assertThat(estimate.phase()).isEqualTo("TO_PICKUP");
        // (1.1 km rider leg + 5.18 km main leg) × 1.3 ≈ 8.18 km: the pickup leg
        // must show up as extra road distance, not be silently dropped.
        assertThat(estimate.distanceMeters()).isBetween(8_050L, 8_300L);
        assertThat(estimate.distanceMeters())
                .isGreaterThan(provisionalRoadDistance() + 1_300);
    }

    @Test
    void missingGeoPositionFallsBackToPersistedRiderCoordinates() {
        UUID riderId = UUID.randomUUID();
        Order order = order(OrderStatus.READY, riderId, null);
        when(geo.position(RiderRedisKeys.GEO, riderId.toString())).thenReturn(List.of());
        Rider rider = mock(Rider.class);
        when(rider.getLastLat()).thenReturn(RESTO_LAT + 0.01);
        when(rider.getLastLng()).thenReturn(RESTO_LNG);
        when(riderRepository.findById(riderId)).thenReturn(Optional.of(rider));

        EtaEstimate estimate = service.refresh(order);

        assertThat(estimate.phase()).isEqualTo("TO_PICKUP");
        assertThat(estimate.distanceMeters()).isBetween(8_050L, 8_300L);
    }

    @Test
    void deliveredOrderHasNoTimeRemaining() {
        Order order = order(OrderStatus.DELIVERED, null, 6_739L);
        EtaEstimate estimate = service.refresh(order);

        assertThat(estimate.etaSeconds()).isZero();
        assertThat(estimate.distanceMeters()).isEqualTo(6_739L);
        assertThat(estimate.phase()).isEqualTo("DELIVERED");
        verify(order).updateEta(0, 6_739L);
    }

    @Test
    void cancelledOrderDropsTheEtaEntirely() {
        Order order = order(OrderStatus.CANCELLED, null, 6_739L);
        EtaEstimate estimate = service.refresh(order);

        assertThat(estimate.etaSeconds()).isNull();
        assertThat(estimate.phase()).isEqualTo("CANCELLED");
        verify(order).updateEta(null, 6_739L);
    }

    @Test
    void etaNeverDropsBelowTheConfiguredFloor() {
        // Restaurant sitting on the destination: zero distance must still read as
        // "at least one minute away" rather than "arrived already".
        Order order = order(OrderStatus.ACCEPTED, null, null);
        when(order.getDestinationLat()).thenReturn(RESTO_LAT);
        when(order.getDestinationLng()).thenReturn(RESTO_LNG);

        EtaEstimate estimate = service.refresh(order);

        assertThat(estimate.etaSeconds()).isEqualTo(60);
        assertThat(estimate.distanceMeters()).isZero();
    }

    // ---------------------------------------------------------------- ping throttle

    @Test
    void stationaryPingDoesNotWriteButAMovedPingDoes() {
        UUID riderId = UUID.randomUUID();
        // Stored row reflects the current pickup-phase estimate with the rider
        // 0.01° north of the restaurant, i.e. what the assignment wrote.
        double riderLeg = Geo.haversineMeters(RESTO_LAT + 0.01, RESTO_LNG,
                RESTO_LAT, RESTO_LNG);
        double mainLeg = Geo.haversineMeters(RESTO_LAT, RESTO_LNG, DEST_LAT, DEST_LNG);
        long stored = Math.round((riderLeg + mainLeg) * EtaService.ROAD_DISTANCE_FACTOR);
        Order order = order(OrderStatus.READY, riderId, stored);
        when(geo.position(RiderRedisKeys.GEO, riderId.toString()))
                .thenReturn(List.of(new Point(RESTO_LNG, RESTO_LAT + 0.01)));

        // Rider has not moved: remaining distance is within the 75 m stale window.
        EtaEstimate stationary = service.refreshOnPing(lastOrderId, RESTO_LAT + 0.01,
                RESTO_LNG);
        assertThat(stationary.persisted()).isFalse();
        verify(order, never()).updateEta(any(), any());

        // Rider moved ~2.2 km away: far outside the window, the row must be rewritten.
        EtaEstimate moved = service.refreshOnPing(lastOrderId, RESTO_LAT + 0.02, RESTO_LNG);
        assertThat(moved.persisted()).isTrue();
        assertThat(moved.distanceMeters())
                .isGreaterThan(stationary.distanceMeters() + 1_000);
        verify(order).updateEta(moved.etaSeconds(), moved.distanceMeters());
    }

    // ---------------------------------------------------------------- helpers

    private long provisionalRoadDistance() {
        double straight = Geo.haversineMeters(RESTO_LAT, RESTO_LNG, DEST_LAT, DEST_LNG);
        return Math.round(straight * EtaService.ROAD_DISTANCE_FACTOR);
    }

    private Order order(OrderStatus status, UUID assignedRiderId, Long storedDistance) {
        Restaurant restaurant = mock(Restaurant.class);
        when(restaurant.getLat()).thenReturn(RESTO_LAT);
        when(restaurant.getLng()).thenReturn(RESTO_LNG);
        Order order = mock(Order.class);
        when(order.getStatus()).thenReturn(status);
        when(order.getRestaurant()).thenReturn(restaurant);
        when(order.getDestinationLat()).thenReturn(DEST_LAT);
        when(order.getDestinationLng()).thenReturn(DEST_LNG);
        when(order.getAssignedRiderId()).thenReturn(assignedRiderId);
        when(order.getEtaDistanceMeters()).thenReturn(storedDistance);
        lastOrderId = UUID.randomUUID();
        when(orderRepository.findById(lastOrderId)).thenReturn(Optional.of(order));
        return order;
    }
}
