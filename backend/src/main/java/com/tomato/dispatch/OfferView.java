package com.tomato.dispatch;

/** Rider-facing view of a dispatch offer. */
public record OfferView(String offerId, String orderId, String riderId, String status,
                        int attempt, java.time.Instant createdAt, java.time.Instant expiresAt,
                        long secondsUntilExpiry) {}
