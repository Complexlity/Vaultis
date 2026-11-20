package com.complex.gateway.statemachine;


//while similar object with PaymentModel.PaymentStatus, payment event is different because it's possible there are many other events that do some functions and return one of the payment states. So in future, you would only need to add that event here while the payment states remain as is
public enum PaymentEvent {
    AUTHORIZE,
    CAPTURE,
    VOID,
    REFUND,
    DECLINE
}
