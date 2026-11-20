package com.complex.gateway.statemachine;

import java.util.Set;

import org.springframework.stereotype.Component;

@Component
public class PaymentStateMachine {

    public boolean canApply(PaymentState current, PaymentEvent event) {
        return current.targetFor(event) != null;
    }

    public Set<PaymentEvent> allowedEvents(PaymentState current) {
        return current.allowedEvents();
    }

    public PaymentState next(PaymentState current, PaymentEvent event) {
        PaymentState target = current.targetFor(event);
        if (target == null) {
            throw new InvalidTransitionException(current, event, allowedEvents(current));
        }
        return target;
    }
}
