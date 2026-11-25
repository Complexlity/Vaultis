package com.complex.gateway.recovery;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.complex.gateway.model.PaymentModel;
import com.complex.gateway.repository.PaymentRepository;

/**
 * Tracks in-flight bank calls by setting the {@code bankCallPending} flag on
 * the payment and saving it within the caller's transaction.
 *
 * <p>The flag is set <em>before</em> the bank call and saved as part of the
 * normal request transaction. For transient bank failures (caught
 * {@code BankException}), the transaction commits normally with
 * {@code bankCallPending=true}, so {@link RecoveryService} can find and retry
 * the payment on the next startup.
 *
 * <p>Note: if the JVM crashes hard between the bank call and the transaction
 * commit, the flag will not be persisted. That window is unavoidable without a
 * separate transaction (which SQLite does not support reliably via
 * {@code Propagation.REQUIRES_NEW}).
 */
@Service
public class BankCallTracker {

    private final PaymentRepository paymentRepository;

    public BankCallTracker(PaymentRepository paymentRepository) {
        this.paymentRepository = paymentRepository;
    }

    /**
     * Marks a payment as having a bank call in flight. Sets the flag in memory
     * and persists it immediately via the caller's transaction.
     */
    @Transactional
    public void markInFlight(PaymentModel payment, String operation) {
        payment.setBankCallPending(true);
        payment.setBankCallOperation(operation);
        paymentRepository.save(payment);
    }

    /**
     * Clears the in-flight flag after a bank call completes. Sets the flag in
     * memory and persists it immediately via the caller's transaction.
     */
    @Transactional
    public void clearInFlight(PaymentModel payment) {
        payment.setBankCallPending(false);
        payment.setBankCallOperation(null);
        paymentRepository.save(payment);
    }
}
