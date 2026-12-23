package com.tomato.dispatch;

import java.util.UUID;

/**
 * Builds the JSON payload for outbox events without dragging a mapper into the
 * order module. Values are UUIDs and integers, so string concatenation is safe.
 */
public final class DispatchPayloads {

    private DispatchPayloads() {}

    public static String readyForDispatch(UUID orderId, int attempt) {
        return "{\"orderId\":\"" + orderId + "\",\"attempt\":" + attempt + "}";
    }
}
