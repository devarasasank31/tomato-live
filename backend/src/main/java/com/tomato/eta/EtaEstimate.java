package com.tomato.eta;

/**
 * A computed ETA.
 *
 * @param etaSeconds     remaining seconds (0 when delivered, null when cancelled)
 * @param distanceMeters remaining road distance in meters (null when cancelled)
 * @param phase          which leg the estimate covers: PROVISIONAL (restaurant →
 *                       destination, no rider yet), TO_PICKUP (rider → restaurant →
 *                       destination) or TO_DESTINATION (rider → destination)
 * @param persisted      true when this estimate was written to the order row
 */
public record EtaEstimate(Integer etaSeconds, Long distanceMeters, String phase,
                          boolean persisted) {}
