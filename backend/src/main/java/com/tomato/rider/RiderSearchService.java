package com.tomato.rider;

import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Nearest-rider search over the Redis GEO set.
 *
 * <p>Dispatch reads from Redis only: the GEO member gives the candidate set and distance order,
 * the presence key removes riders whose last ping is older than the offline threshold, and a
 * capacity lookup removes riders already at their load limit. PostgreSQL is never scanned for a
 * dispatch decision.
 */
@Service
public class RiderSearchService {

    public record NearbyRider(UUID riderId, double lat, double lng, double distanceMeters,
                              int capacity, int activeLoad) {}

    private final StringRedisTemplate redis;
    private final RiderRepository riderRepository;
    private final RiderLocationService locationService;
    private final AppProperties properties;

    public RiderSearchService(StringRedisTemplate redis, RiderRepository riderRepository,
                              RiderLocationService locationService, AppProperties properties) {
        this.redis = redis;
        this.riderRepository = riderRepository;
        this.locationService = locationService;
        this.properties = properties;
    }

    /**
     * Riders within {@code radiusMeters} of the point, nearest first, online (fresh presence)
     * and with spare capacity.
     *
     * @throws ApiException.badRequest when the radius is outside the configured range
     */
    public List<NearbyRider> findNearby(double lat, double lng, long radiusMeters) {
        if (radiusMeters <= 0 || radiusMeters > properties.rider().maxRadiusMeters()) {
            throw ApiException.badRequest(
                    "radiusMeters must be between 1 and " + properties.rider().maxRadiusMeters());
        }

        // DistanceUnit.METERS makes Redis return distances in meters, so GeoResult#getDistance
        // reads straight from getValue() (getNormalizedValue would be radians instead).
        var meters = RedisGeoCommands.DistanceUnit.METERS;
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = redis.opsForGeo().radius(
                RiderRedisKeys.GEO,
                new Circle(new Point(lng, lat), new Distance(radiusMeters, meters)),
                RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs()
                        .includeCoordinates()
                        .includeDistance()
                        .sortAscending()
                        .limit(properties.rider().searchCandidateLimit()));

        List<NearbyRider> nearby = new ArrayList<>();
        if (results == null) {
            return nearby;
        }
        for (GeoResult<RedisGeoCommands.GeoLocation<String>> result : results) {
            UUID riderId = UUID.fromString(result.getContent().getName());
            if (!locationService.isPresent(riderId)) {
                continue;
            }
            Rider rider = riderRepository.findById(riderId).orElse(null);
            if (rider == null || !rider.hasCapacity()) {
                continue;
            }
            Point point = result.getContent().getPoint();
            nearby.add(new NearbyRider(riderId, point.getY(), point.getX(),
                    result.getDistance().getValue(),
                    rider.getCapacity(), rider.getActiveLoad()));
        }
        nearby.sort(Comparator.comparingDouble(NearbyRider::distanceMeters));
        return nearby;
    }
}
