package com.complex.gateway.reconciliation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.complex.gateway.model.PaymentModel;
import com.complex.gateway.repository.PaymentRepository;

import java.util.List;

@Service
public class ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    @Value("${reconciliation.enabled:false}")
    private boolean enabled;

    private final PaymentRepository paymentRepository;

    public ReconciliationService(PaymentRepository paymentRepository) {
        this.paymentRepository = paymentRepository;
    }

    /**
     * Runs on a fixed delay. When reconciliation.enabled=true, finds payments
     * still in PENDING with no bank authorization and logs them for review.
     */
    @Scheduled(fixedDelayString = "${reconciliation.interval.ms:300000}")
    public void reconcilePendingPayments() {
        if (!enabled) {
            return;
        }

        List<PaymentModel> stuck = paymentRepository.findByStatus(PaymentModel.PaymentStatus.PENDING);

        for (PaymentModel payment : stuck) {
            if (payment.getAuthorizationId() != null) {
                continue; // already authorized, not truly stuck
            }

            log.warn(
                    "Reconciliation: payment {} for order {} is still PENDING with no bank authorization. "
                            + "Amount: {} cents. Customer: {}. Client retry or manual review needed.",
                    payment.getId(), payment.getOrderId(), payment.getAmount(), payment.getCustomerId()
            );
        }

        if (!stuck.isEmpty()) {
            log.info("Reconciliation complete. {} payment(s) still PENDING without authorization.", stuck.size());
        }
    }
}
