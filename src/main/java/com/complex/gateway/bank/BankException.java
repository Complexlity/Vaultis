package com.complex.gateway.bank;

/**
 * Thrown when the mock bank cannot process a request.
 * transientFailure = true  -> a 5xx error or network issue; safe to retry
 * transientFailure = false -> a 4xx error (bad card, insufficient funds, etc.); do not retry
 */
public class BankException extends RuntimeException {

    private final boolean transientFailure;

    public BankException(String message, boolean transientFailure) {
        super(message);
        this.transientFailure = transientFailure;
    }

    public boolean isTransientFailure() {
        return transientFailure;
    }
}
