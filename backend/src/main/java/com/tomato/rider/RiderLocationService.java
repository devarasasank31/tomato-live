package com.tomato.rider;

import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import com.tomato.tracking.TrackingEvents;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ingests rider location pings (every 5 s per rider).
 *
 * <p>Redis holds the live position used for nearest-rider searches; PostgreSQL is only updated
 * once per {@code location-persist-throttle-seconds} so high-frequency pings never flood the
 * database. The presence key TTL is the offline signal.
 */
@Service
public class RiderLocationService {

    public record LocationPing(UUID riderId, double lat, double lng, Instant recordedAt,
                               boolean persistedToDatabase) {}

    private final StringRedisTemplate redis;
    private final RiderRepository riderRepository;
    private final AppProperties properties;
    private final ApplicationEventPublisher publisher;

    public RiderLocationService(StringRedisTemplate redis, RiderRepository riderRepository,
                                AppProperties properties, ApplicationEventPublisher publisher) {
        this.redis = redis;
        this.riderRepository = riderRepository;
        this.properties = properties;
        this.publisher = publisher;
    }

    @Transactional
    public LocationPing record(UUID riderId, double lat, double lng) {
        validate(lat, lng);
        Instant now = Instant.now();

        redis.opsForGeo().add(RiderRedisKeys.GEO, new Point(lng, lat), riderId.toString());
        redis.opsForValue().set(RiderRedisKeys.presence(riderId),
                presenceValue(lat, lng, now),
                properties.rider().offlineAfterSeconds(), java.util.concurrent.TimeUnit.SECONDS);

        Instant throttleBefore = now.minus(
                properties.rider().locationPersistThrottleSeconds(), ChronoUnit.SECONDS);
        boolean persisted = riderRepository.recordLocationIfDue(riderId, lat, lng, now,
                throttleBefore) > 0;

        // AFTER_COMMIT listener fans this out to the rider's active orders (ETA
        // refresh + live stream), still inside this transaction scope.
        publisher.publishEvent(new TrackingEvents.RiderMoved(riderId, lat, lng, now));

        return new LocationPing(riderId, lat, lng, now, persisted);
    }

    /** True while the rider's presence key exists and is younger than the offline threshold. */
    public boolean isPresent(UUID riderId) {
        String value = redis.opsForValue().get(RiderRedisKeys.presence(riderId));
        return value != null && isFresh(value, Instant.now());
    }

    /**
     * Immediately drops a rider out of dispatch eligibility: the presence key is deleted so
     * every search excludes them, and the database row is marked OFFLINE.
     */
    @Transactional
    public void markOffline(UUID riderId) {
        redis.delete(RiderRedisKeys.presence(riderId));
        riderRepository.findById(riderId).ifPresent(rider -> rider.markOffline(Instant.now()));
    }

    static String presenceValue(double lat, double lng, Instant at) {
        return String.format(java.util.Locale.ROOT, "%.6f,%.6f,%d", lat, lng,
                at.toEpochMilli());
    }

    /** Parses {@code lat,lng,epochMillis} and checks it against the configured offline window. */
    boolean isFresh(String presenceValue, Instant now) {
        int lastComma = presenceValue.lastIndexOf(',');
        if (lastComma < 0) {
            return false;
        }
        try {
            long epochMillis = Long.parseLong(presenceValue.substring(lastComma + 1));
            long ageMillis = now.toEpochMilli() - epochMillis;
            long maxAgeMillis = properties.rider().offlineAfterSeconds() * 1000;
            return ageMillis >= 0 && ageMillis <= maxAgeMillis;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static void validate(double lat, double lng) {
        if (lat < -90 || lat > 90 || lng < -180 || lng > 180) {
            throw ApiException.badRequest("Coordinates are out of range");
        }
    }
}
