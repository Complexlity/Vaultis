package com.complex.gateway.statemachine;

import java.util.Set;

import com.complex.gateway.model.PaymentModel.PaymentStatus;

public class InvalidTransitionException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    private final PaymentStatus from;
    private final PaymentEvent event;
    private final Set<PaymentEvent> allowedEvents;

    public InvalidTransitionException(
            PaymentStatus from,
            PaymentEvent event,
            Set<PaymentEvent> allowedEvents) {
        this(from, event, allowedEvents,
                "Cannot " + event + " a payment in state " + from);
    }

    public InvalidTransitionException(
            PaymentStatus from,
            PaymentEvent event,
            Set<PaymentEvent> allowedEvents,
            String message) {
        super(message);
        this.from = from;
        this.event = event;
        this.allowedEvents = Set.copyOf(allowedEvents);
    }

    public PaymentStatus getFrom() {
        return from;
    }

    public PaymentEvent getEvent() {
        return event;
    }

    public Set<PaymentEvent> getAllowedEvents() {
        return allowedEvents;
    }
}
