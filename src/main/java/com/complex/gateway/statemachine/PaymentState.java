package com.complex.gateway.statemachine;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;


public enum PaymentState {
    PENDING,
    AUTHORIZED,
    CAPTURED,
    REFUNDED,
    VOIDED,
    DECLINED;

    private static final Map<PaymentState, Map<PaymentEvent, PaymentState>> TRANSITIONS =
            new EnumMap<>(PaymentState.class);

    static {
        TRANSITIONS.put(PENDING, Map.of(PaymentEvent.AUTHORIZE, AUTHORIZED));
        TRANSITIONS.put(AUTHORIZED, Map.of(
                PaymentEvent.CAPTURE, CAPTURED,
                PaymentEvent.VOID, VOIDED));
        TRANSITIONS.put(CAPTURED, Map.of(PaymentEvent.REFUND, REFUNDED));
        TRANSITIONS.put(REFUNDED, Map.of());
        TRANSITIONS.put(VOIDED, Map.of());
        TRANSITIONS.put(DECLINED, Map.of());
    }

    PaymentState targetFor(PaymentEvent event) {
        return TRANSITIONS.get(this).get(event);
    }

    public Set<PaymentEvent> allowedEvents() {
        return Collections.unmodifiableSet(TRANSITIONS.get(this).keySet());
    }
}
