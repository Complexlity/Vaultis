package com.complex.gateway.statemachine;

public enum PaymentEvent {
    AUTHORIZE,
    CAPTURE,
    VOID,
    REFUND
}
