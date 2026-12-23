package com.tomato.rider;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RiderRepository extends JpaRepository<Rider, UUID> {

    Optional<Rider> findByUserId(UUID userId);

    long countByStatus(Rider.Status status);

    /** Locks the rider row for the duration of the calling transaction (load updates). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Rider r where r.id = :id")
    Optional<Rider> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Writes the rider's latest position only when the last persisted position is older than
     * {@code throttleBefore}. One statement, so concurrent pings cannot both pass the check.
     *
     * @return 1 when the row was updated, 0 when the write was throttled
     */
    @Modifying
    @Query(value = """
            UPDATE riders
               SET last_lat = :lat, last_lng = :lng, last_location_at = :at,
                   last_seen_at = :at, status = 'ONLINE', updated_at = now()
             WHERE id = :id
               AND (last_location_at IS NULL OR last_location_at < :throttleBefore)
            """, nativeQuery = true)
    int recordLocationIfDue(@Param("id") UUID id, @Param("lat") double lat,
                            @Param("lng") double lng, @Param("at") Instant at,
                            @Param("throttleBefore") Instant throttleBefore);

    /**
     * Marks riders with no fresh persisted position as OFFLINE. The sweep complements the Redis
     * presence TTL: Redis decides real-time eligibility, this keeps the database consistent.
     *
     * @return the number of riders moved to OFFLINE
     */
    @Modifying
    @Query(value = """
            UPDATE riders
               SET status = 'OFFLINE', updated_at = now()
             WHERE status = 'ONLINE'
               AND (last_seen_at IS NULL OR last_seen_at < :offlineBefore)
            """, nativeQuery = true)
    int markStaleOnlineRidersOffline(@Param("offlineBefore") Instant offlineBefore);
}
