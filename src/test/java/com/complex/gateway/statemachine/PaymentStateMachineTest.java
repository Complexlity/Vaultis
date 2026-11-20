package com.complex.gateway.statemachine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.complex.gateway.model.PaymentModel;

class PaymentStateMachineTest {

    private final PaymentStateMachine stateMachine = new PaymentStateMachine();

    @Test
    void allowsEachLifecycleTransition() {
        assertThat(stateMachine.next(PaymentModel.PaymentStatus.PENDING, PaymentEvent.AUTHORIZE))
                .isEqualTo(PaymentModel.PaymentStatus.AUTHORIZED);
        assertThat(stateMachine.next(PaymentModel.PaymentStatus.AUTHORIZED, PaymentEvent.CAPTURE))
                .isEqualTo(PaymentModel.PaymentStatus.CAPTURED);
        assertThat(stateMachine.next(PaymentModel.PaymentStatus.AUTHORIZED, PaymentEvent.VOID))
                .isEqualTo(PaymentModel.PaymentStatus.VOIDED);
        assertThat(stateMachine.next(PaymentModel.PaymentStatus.CAPTURED, PaymentEvent.REFUND))
                .isEqualTo(PaymentModel.PaymentStatus.REFUNDED);
    }

    @Test
    void rejectsTransitionsOutsideTheLifecycle() {
        assertRejected(PaymentModel.PaymentStatus.PENDING, PaymentEvent.CAPTURE);
        assertRejected(PaymentModel.PaymentStatus.PENDING, PaymentEvent.VOID);
        assertRejected(PaymentModel.PaymentStatus.PENDING, PaymentEvent.REFUND);
        assertRejected(PaymentModel.PaymentStatus.AUTHORIZED, PaymentEvent.AUTHORIZE);
        assertRejected(PaymentModel.PaymentStatus.CAPTURED, PaymentEvent.CAPTURE);
        assertRejected(PaymentModel.PaymentStatus.CAPTURED, PaymentEvent.VOID);
        assertRejected(PaymentModel.PaymentStatus.CAPTURED, PaymentEvent.AUTHORIZE);
        assertRejected(PaymentModel.PaymentStatus.REFUNDED, PaymentEvent.AUTHORIZE);
        assertRejected(PaymentModel.PaymentStatus.REFUNDED, PaymentEvent.CAPTURE);
        assertRejected(PaymentModel.PaymentStatus.REFUNDED, PaymentEvent.VOID);
        assertRejected(PaymentModel.PaymentStatus.REFUNDED, PaymentEvent.REFUND);
        assertRejected(PaymentModel.PaymentStatus.VOIDED, PaymentEvent.AUTHORIZE);
        assertRejected(PaymentModel.PaymentStatus.VOIDED, PaymentEvent.CAPTURE);
        assertRejected(PaymentModel.PaymentStatus.VOIDED, PaymentEvent.VOID);
        assertRejected(PaymentModel.PaymentStatus.VOIDED, PaymentEvent.REFUND);
    }

    @Test
    void exposesAllowedEventsForEveryState() {
        assertThat(stateMachine.allowedEvents(PaymentModel.PaymentStatus.PENDING))
                .containsExactlyInAnyOrder(PaymentEvent.AUTHORIZE, PaymentEvent.DECLINE);
        assertThat(stateMachine.allowedEvents(PaymentModel.PaymentStatus.AUTHORIZED))
                .containsExactlyInAnyOrder(PaymentEvent.CAPTURE, PaymentEvent.VOID);
        assertThat(stateMachine.allowedEvents(PaymentModel.PaymentStatus.CAPTURED))
                .containsExactly(PaymentEvent.REFUND);
        assertThat(stateMachine.allowedEvents(PaymentModel.PaymentStatus.REFUNDED)).isEmpty();
        assertThat(stateMachine.allowedEvents(PaymentModel.PaymentStatus.VOIDED)).isEmpty();
        assertThat(stateMachine.allowedEvents(PaymentModel.PaymentStatus.DECLINED)).isEmpty();
    }

    @Test
    void allowedEventsCannotBeModified() {
        assertThatThrownBy(() -> stateMachine.allowedEvents(PaymentModel.PaymentStatus.PENDING)
                .add(PaymentEvent.CAPTURE))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    private void assertRejected(PaymentModel.PaymentStatus current, PaymentEvent event) {
        assertThat(stateMachine.canApply(current, event)).isFalse();
        assertThatThrownBy(() -> stateMachine.next(current, event))
                .isInstanceOf(InvalidTransitionException.class)
                .hasMessage("Cannot " + event + " a payment in state " + current)
                .satisfies(exception -> {
                    InvalidTransitionException invalid = (InvalidTransitionException) exception;
                    assertThat(invalid.getFrom()).isEqualTo(current);
                    assertThat(invalid.getEvent()).isEqualTo(event);
                    assertThat(invalid.getAllowedEvents()).isEqualTo(current.allowedEvents());
                });
    }
}
