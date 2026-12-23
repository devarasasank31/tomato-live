package com.tomato.dispatch;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RiderOfferRepository extends JpaRepository<RiderOffer, Long> {

    Optional<RiderOffer> findByOrderIdAndStatus(UUID orderId, RiderOffer.Status status);

    List<RiderOffer> findByRiderIdAndStatusOrderByCreatedAtDesc(UUID riderId,
                                                                RiderOffer.Status status);

    List<RiderOffer> findByStatusAndExpiresAtBefore(RiderOffer.Status status, Instant cutoff);

    long countByOrderIdAndStatus(UUID orderId, RiderOffer.Status status);

    long countByStatus(RiderOffer.Status status);

    /** Locks the offer row for the duration of the calling transaction. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from RiderOffer o where o.id = :id")
    Optional<RiderOffer> findByIdForUpdate(@Param("id") Long id);

    /** Locks the live offer of an order, if any (lock ordering: order first, then offer). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from RiderOffer o where o.orderId = :orderId and o.status = :status")
    Optional<RiderOffer> findByOrderIdAndStatusForUpdate(@Param("orderId") UUID orderId,
                                                         @Param("status") RiderOffer.Status status);

    /**
     * Conditional PENDING → EXPIRED transition. The WHERE clause makes concurrent
     * acceptance and expiry mutually exclusive: whoever commits second sees zero
     * rows updated instead of overwriting the other's outcome.
     *
     * @return 1 when this call performed the transition, 0 when it lost the race
     */
    @Modifying
    @Query(value = """
            UPDATE rider_offers
               SET status = 'EXPIRED', responded_at = :at
             WHERE id = :id
               AND status = 'PENDING'
            """, nativeQuery = true)
    int expireIfPending(@Param("id") Long id, @Param("at") Instant at);
}
