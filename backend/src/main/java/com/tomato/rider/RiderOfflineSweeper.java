package com.tomato.rider;

import com.tomato.config.AppProperties;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps the database consistent with Redis presence.
 *
 * <p>Redis presence TTLs are the real-time offline signal used by dispatch (a rider missing
 * pings for 60 s is excluded immediately, without waiting for any sweep). This sweep only
 * mirrors that state into the {@code riders} table so admin views and historical queries see
 * OFFLINE rather than a stale ONLINE flag.
 */
@Component
public class RiderOfflineSweeper {

    private static final Logger log = LoggerFactory.getLogger(RiderOfflineSweeper.class);

    private final RiderRepository riderRepository;
    private final AppProperties properties;

    public RiderOfflineSweeper(RiderRepository riderRepository, AppProperties properties) {
        this.riderRepository = riderRepository;
        this.properties = properties;
    }

    /** Marks riders whose last ping is older than the offline window as OFFLINE. */
    @Scheduled(fixedDelayString = "${tomato.rider.offline-sweep-ms}")
    @Transactional
    public void sweep() {
        Instant offlineBefore = Instant.now().minus(properties.rider().offlineAfterSeconds(),
                ChronoUnit.SECONDS);
        int marked = riderRepository.markStaleOnlineRidersOffline(offlineBefore);
        if (marked > 0) {
            log.info("Marked {} rider(s) offline after missing the presence window", marked);
        }
    }
}
