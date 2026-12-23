package com.tomato.rider;

import java.util.UUID;

/**
 * Redis key structures for live rider state.
 *
 * <ul>
 *   <li>{@code tomato:rider:geo} — GEO set, member = rider id, score = (lng, lat). Updated on
 *       every location ping; positions persist but are only trusted together with presence.</li>
 *   <li>{@code tomato:rider:presence:<id>} — STRING {@code lat,lng,epochMillis} with a TTL of
 *       {@code tomato.rider.offline-after-seconds}. A missing or stale key means the rider is
 *       offline, which is how offline riders are excluded from dispatch without scanning
 *       PostgreSQL.</li>
 * </ul>
 */
public final class RiderRedisKeys {

    public static final String GEO = "tomato:rider:geo";

    private RiderRedisKeys() {}

    public static String presence(UUID riderId) {
        return "tomato:rider:presence:" + riderId;
    }
}
