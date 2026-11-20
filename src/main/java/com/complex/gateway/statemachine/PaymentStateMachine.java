package com.complex.gateway.statemachine;

import java.util.Set;

import com.complex.gateway.model.PaymentModel.PaymentStatus;

import org.springframework.stereotype.Component;

@Component
public class PaymentStateMachine {

    public boolean canApply(PaymentStatus current, PaymentEvent event) {
        return current.targetFor(event) != null;
    }

    public Set<PaymentEvent> allowedEvents(PaymentStatus current) {
        return current.allowedEvents();
    }

    public PaymentStatus next(PaymentStatus current, PaymentEvent event) {
        PaymentStatus target = current.targetFor(event);
        if (target == null) {
            throw new InvalidTransitionException(current, event, allowedEvents(current));
        }
        return target;
    }
}
