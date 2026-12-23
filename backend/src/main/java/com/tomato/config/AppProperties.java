package com.tomato.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato")
public record AppProperties(Jwt jwt, Payment payment, Dispatch dispatch, Rider rider,
                            Eta eta, Eval eval, Llm llm, Cors cors, Order order) {

    public record Jwt(String secret, long ttlMinutes) {}

    public record Payment(String webhookSecret, long timestampToleranceSeconds) {}

    public record Dispatch(long offerTtlSeconds, String consumerGroup, String consumerName,
                           long pollTimeoutMs, int maxDeliveryAttempts, long retryBackoffMs,
                           long noRiderMaxAttempts, long noRiderRetryMs, long outboxPollMs,
                           int outboxBatchSize) {}

    public record Rider(long offlineAfterSeconds, long locationPersistThrottleSeconds,
                        long maxRadiusMeters, long defaultRadiusMeters, long offlineSweepMs,
                        int searchCandidateLimit) {}

    public record Eta(double averageSpeedKmh, long staleThresholdMeters, long minRemainingSeconds) {}

    public record Eval(boolean actorsEnabled) {}

    public record Llm(String providerUrl, String apiKey, String model, long timeoutSeconds) {}

    public record Cors(String allowedOrigins) {}

    public record Order(long deliveryFeeCents) {}
}
