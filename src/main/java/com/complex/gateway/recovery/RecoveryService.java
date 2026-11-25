package com.complex.gateway.recovery;

import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import com.complex.gateway.bank.BankCaptureRequest;
import com.complex.gateway.bank.BankCaptureResponse;
import com.complex.gateway.bank.BankClient;
import com.complex.gateway.bank.BankRefundRequest;
import com.complex.gateway.bank.BankRefundResponse;
import com.complex.gateway.bank.BankVoidRequest;
import com.complex.gateway.bank.BankVoidResponse;
import com.complex.gateway.model.PaymentModel;
import com.complex.gateway.repository.PaymentRepository;

@Service
public class RecoveryService {

    private static final Logger log = LoggerFactory.getLogger(RecoveryService.class);

    @Value("${recovery.enabled:false}")
    private boolean enabled;

    private final PaymentRepository paymentRepository;
    private final BankClient bankClient;

    public RecoveryService(PaymentRepository paymentRepository, BankClient bankClient) {
        this.paymentRepository = paymentRepository;
        this.bankClient = bankClient;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Async 
    public void recover() {
        if (!enabled) {
            log.debug("Crash recovery disabled (recovery.enabled=false). Skipping.");
            return;
        }

        log.info("Starting active crash recovery...");

        List<PaymentModel> pending = paymentRepository.findByBankCallPending(true);
        if (pending.isEmpty()) {
            log.info("No pending bank calls to recover.");
            return;
        }

        for (PaymentModel payment : pending) {
            try {
                recoverPayment(payment);
            } catch (Exception e) {
                log.warn(
                        "Crash recovery: failed to recover payment {} (order {}): {}. "
                                + "Bank call remains pending; will be retried on next startup.",
                        payment.getId(), payment.getOrderId(), e.getMessage()
                );
            }
        }

        log.info("Active crash recovery complete.");
    }

    private void recoverPayment(PaymentModel payment) {
        String operation = payment.getBankCallOperation();

        switch (operation != null ? operation : "") {
            case "AUTHORIZE" -> recoverAuthorize(payment);
            case "CAPTURE" -> recoverCapture(payment);
            case "VOID" -> recoverVoid(payment);
            case "REFUND" -> recoverRefund(payment);
            default -> log.warn(
                    "Crash recovery: payment {} (order {}) has bankCallPending=true "
                            + "but no recognized operation. Leaving for manual review.",
                    payment.getId(), payment.getOrderId()
            );
        }
    }

    private void recoverAuthorize(PaymentModel payment) {
        log.warn(
                "Crash recovery: payment {} (order {}) is PENDING with an interrupted "
                        + "authorize call. Card details are not stored, so automatic retry "
                        + "is not possible. Client should retry or manual review is needed. "
                        + "Amount: {} cents.",
                payment.getId(), payment.getOrderId(), payment.getAmount()
        );
        payment.setBankCallPending(false);
        payment.setBankCallOperation(null);
        paymentRepository.save(payment);
    }

    private void recoverCapture(PaymentModel payment) {
        BankCaptureRequest bankRequest = new BankCaptureRequest(
                payment.getAuthorizationId(),
                payment.getAmount()
        );
        String bankIdempotencyKey = "gw-cap-" + payment.getId();

        BankCaptureResponse bankResponse = bankClient.capture(bankRequest, bankIdempotencyKey);

        if (payment.getStatus() == PaymentModel.PaymentStatus.AUTHORIZED) {
            payment.capture(bankResponse.getCaptureId()); // transitions + sets ID + timestamp
        } else {
            payment.setCaptureId(bankResponse.getCaptureId());
            payment.setCapturedAt(Instant.now());
        }
        payment.setBankCallPending(false);
        payment.setBankCallOperation(null);
        paymentRepository.save(payment);

        log.info(
                "Crash recovery: recovered capture for payment {} (order {}). "
                        + "Bank capture id: {}.",
                payment.getId(), payment.getOrderId(), bankResponse.getCaptureId()
        );
    }

    private void recoverVoid(PaymentModel payment) {
        BankVoidRequest bankRequest = new BankVoidRequest(
                payment.getAuthorizationId()
        );
        String bankIdempotencyKey = "gw-void-" + payment.getId();

        BankVoidResponse bankResponse = bankClient.voidAuthorization(bankRequest, bankIdempotencyKey);

        if (payment.getStatus() == PaymentModel.PaymentStatus.AUTHORIZED) {
            payment.voidPayment(bankResponse.getVoidId()); // transitions + sets ID + timestamp
        } else {
            payment.setVoidId(bankResponse.getVoidId());
            payment.setVoidedAt(Instant.now());
        }
        payment.setBankCallPending(false);
        payment.setBankCallOperation(null);
        paymentRepository.save(payment);

        log.info(
                "Crash recovery: recovered void for payment {} (order {}). "
                        + "Bank void id: {}.",
                payment.getId(), payment.getOrderId(), bankResponse.getVoidId()
        );
    }

    private void recoverRefund(PaymentModel payment) {
        BankRefundRequest bankRequest = new BankRefundRequest(
                payment.getCaptureId(),
                payment.getAmount()
        );
        String bankIdempotencyKey = "gw-refund-" + payment.getId();

        BankRefundResponse bankResponse = bankClient.refund(bankRequest, bankIdempotencyKey);

        if (payment.getStatus() == PaymentModel.PaymentStatus.CAPTURED) {
            payment.refund(bankResponse.getRefundId()); // transitions + sets ID + timestamp
        } else {
    
            payment.setRefundId(bankResponse.getRefundId());
            payment.setRefundedAt(Instant.now());
        }
        payment.setBankCallPending(false);
        payment.setBankCallOperation(null);
        paymentRepository.save(payment);

        log.info(
                "Crash recovery: recovered refund for payment {} (order {}). "
                        + "Bank refund id: {}.",
                payment.getId(), payment.getOrderId(), bankResponse.getRefundId()
        );
    }
}
