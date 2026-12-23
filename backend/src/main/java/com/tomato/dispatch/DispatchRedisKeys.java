package com.tomato.dispatch;

/** Redis keys and stream event types used by the dispatch pipeline. */
public final class DispatchRedisKeys {

    /**
     * Redis Stream carrying outbox events from the relay to the dispatch workers.
     * Consumers read through the consumer group configured in
     * {@code tomato.dispatch.consumer-group}.
     */
    public static final String STREAM = "tomato:dispatch:events";

    private DispatchRedisKeys() {}
}
