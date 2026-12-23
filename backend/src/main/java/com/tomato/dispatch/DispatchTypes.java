package com.tomato.dispatch;

/** Event type strings written to the transactional outbox. */
public final class DispatchTypes {

    /**
     * The order reached READY and needs a rider. Carries {@code {"orderId": "...",
     * "attempt": N}} where {@code attempt} is the zero-based dispatch round; the
     * worker gives up after {@code tomato.dispatch.no-rider-max-attempts} rounds.
     */
    public static final String ORDER_READY_FOR_DISPATCH = "ORDER_READY_FOR_DISPATCH";

    private DispatchTypes() {}
}
