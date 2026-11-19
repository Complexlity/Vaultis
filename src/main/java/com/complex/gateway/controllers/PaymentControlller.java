package com.complex.gateway.controllers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.complex.gateway.bank.BankAuthorizationRequest;
import com.complex.gateway.bank.BankAuthorizationResponse;
import com.complex.gateway.bank.BankClient;
import com.complex.gateway.bank.BankException;
import com.complex.gateway.model.IdempotencyModel;
import com.complex.gateway.model.PaymentModel;
import com.complex.gateway.repository.IdempotencyRepository;
import com.complex.gateway.repository.PaymentRepository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@RestController 
@RequestMapping("/api")
public class PaymentControlller {
    
    private final PaymentRepository paymentRepository;
    private final IdempotencyRepository idempotencyRepository;
    private final BankClient bankClient;

    public PaymentControlller(PaymentRepository paymentRepository,
                              IdempotencyRepository idempotencyRepository,
                              BankClient bankClient) {
        this.paymentRepository = paymentRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.bankClient = bankClient;
    }

    @PostMapping("/payments")
    @Transactional
    public ResponseEntity<String> postPayments(
            @Valid @RequestBody CardPaymentRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        
        //temporary for testing
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            idempotencyKey = generateTempIdempotencyKey();
        } else {
            System.out.println("Idem key found...");
            System.out.println("Idempotency Key: " + idempotencyKey);

        }


        String cardNumber = request.card().number();
        String last4 = cardNumber.substring(cardNumber.length() - 4);

        String requestHash = computeRequestHash(request);

        var existing = idempotencyRepository.findById(idempotencyKey);
        if (existing.isPresent()) {
            IdempotencyModel stored = existing.get();
            if (!stored.getRequestHash().equals(requestHash)) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body("Idempotency key reused with a different request body");
            }
            int statusCode = stored.getStatusCode() != null ? stored.getStatusCode() : 200;
            System.out.println("Getting stored response....");
            return ResponseEntity.status(statusCode).body(stored.getResponseBody());
        }

        // Enforce one payment per orderId
        if (paymentRepository.existsByOrderId(request.orderId())) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("Order already has a payment: " + request.orderId());
        }

        PaymentModel payment = new PaymentModel(request.orderId(), request.customerId(), request.amount(), last4);
        try {
            paymentRepository.save(payment);
        } catch (DataIntegrityViolationException e) {
            // Race: a concurrent request inserted the same orderId
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("Order already has a payment: " + request.orderId());
        }

        // Call the mock bank to authorize the payment.
        // The bank idempotency key is derived from our payment id so a retry
        // never asks the bank to authorize the same payment twice.
        BankAuthorizationRequest bankRequest = new BankAuthorizationRequest(
                request.card().number(),
                request.card().cvv(),
                request.card().expMonth(),
                request.card().expYear(),
                request.amount()
        );
        String bankIdempotencyKey = "gw-auth-" + payment.getId();

        try {
            BankAuthorizationResponse bankResponse = bankClient.authorize(bankRequest, bankIdempotencyKey);
            payment.setAuthorizationId(bankResponse.getAuthorizationId());
            payment.setStatus(PaymentModel.PaymentStatus.AUTHORIZED);
            paymentRepository.save(payment);
        } catch (BankException e) {
            if (e.isTransientFailure()) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body("Bank is temporarily unavailable. Please retry later.");
            }
            payment.setStatus(PaymentModel.PaymentStatus.DECLINED);
            paymentRepository.save(payment);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body("Bank declined authorization: " + e.getMessage());
        }

        //return payment reference
        String response = """
                {
                    "paymentReference": "%s"
                }
                """.formatted(payment.getId());

        try {
            IdempotencyModel idem = new IdempotencyModel(idempotencyKey, requestHash, payment.getId());
            idem.setResponseBody(response);
            idem.setStatusCode(HttpStatus.OK.value());
            idempotencyRepository.save(idem);
        } catch (DataIntegrityViolationException e) {
            //used to catch race events
            var winner = idempotencyRepository.findById(idempotencyKey);
            if (winner.isPresent()) {
                IdempotencyModel stored = winner.get();
                if (!stored.getRequestHash().equals(requestHash)) {
                    return ResponseEntity.status(HttpStatus.CONFLICT)
                            .body("Idempotency key reused with a different request body");
                }
                int statusCode = stored.getStatusCode() != null ? stored.getStatusCode() : 200;
                return ResponseEntity.status(statusCode).body(stored.getResponseBody());
            }
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body("Could not process payment: idempotency conflict");
        }

        return ResponseEntity.ok(response);
    }
    
    @GetMapping("/payments")
    public ResponseEntity<Iterable<PaymentModel>> getAllPayments() {
        Iterable<PaymentModel> payments = paymentRepository.findAll();
        return ResponseEntity.<Iterable<PaymentModel>>ok(payments);
    }

    private String generateTempIdempotencyKey() {
        return UUID.randomUUID().toString();
    }

    private String computeRequestHash(CardPaymentRequest request) {
        String input = request.card().number() + "|" + request.amount() + "|"
                + request.orderId() + "|" + request.customerId();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) {
                    hexString.append('0');
                }
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 algorithm not available", e);
        }
    }

    record CardPaymentRequest(

        @Valid @NotNull CardDetails card,

        @NotNull (message = "Payment amount is required")
        Integer amount,

        @NotBlank(message = "order Id is required")
        String orderId,

        @NotBlank (message = "customerId is missing")
        String customerId

    ) {}

    //Only visa is support hence cvv size only 3 (Amex is unsupported and uses 4)
    public record CardDetails(
    @NotBlank String number,
    @Min(1) @Max(12) int expMonth,
    @Min(2026) int expYear,
    @NotBlank @Size(min = 3, max =3) String cvv
) {}

    // Accept card details, amount, `order_id`, `customer_id`. Return payment reference.
}
