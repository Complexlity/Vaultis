package com.complex.gateway.controllers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.SortDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.complex.gateway.bank.BankAuthorizationRequest;
import com.complex.gateway.bank.BankAuthorizationResponse;
import com.complex.gateway.bank.BankCaptureRequest;
import com.complex.gateway.bank.BankCaptureResponse;
import com.complex.gateway.bank.BankClient;
import com.complex.gateway.bank.BankException;
import com.complex.gateway.bank.BankRefundRequest;
import com.complex.gateway.bank.BankRefundResponse;
import com.complex.gateway.bank.BankVoidRequest;
import com.complex.gateway.bank.BankVoidResponse;
import com.complex.gateway.model.IdempotencyModel;
import com.complex.gateway.model.PaymentModel;
import com.complex.gateway.repository.IdempotencyRepository;
import com.complex.gateway.repository.PaymentRepository;
import com.complex.gateway.statemachine.InvalidTransitionException;
import com.complex.gateway.statemachine.PaymentEvent;
import com.complex.gateway.statemachine.PaymentStateMachine;
import com.complex.gateway.recovery.BankCallTracker;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@RestController 
@RequestMapping("/api")
public class PaymentController {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int DEFAULT_PAGE_SIZE = 20;

    //used for local testing
    private static final boolean AUTO_GENERATE_IDEMPOTENCY_KEY = false;

    private final PaymentRepository paymentRepository;
    private final IdempotencyRepository idempotencyRepository;
    private final BankClient bankClient;
    private final PaymentStateMachine paymentStateMachine;
    private final BankCallTracker bankCallTracker;

    public PaymentController(PaymentRepository paymentRepository,
                              IdempotencyRepository idempotencyRepository,
                              BankClient bankClient,
                              PaymentStateMachine paymentStateMachine,
                              BankCallTracker bankCallTracker) {
        this.paymentRepository = paymentRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.bankClient = bankClient;
        this.paymentStateMachine = paymentStateMachine;
        this.bankCallTracker = bankCallTracker;
    }

    @PostMapping("/payments")
    @Transactional
    public ResponseEntity<String> postPayments(
            @Valid @RequestBody CardPaymentRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        
        //temporary for testing
        final String resolvedIdempotencyKey = resolveIdempotencyKey(idempotencyKey);
        if(resolvedIdempotencyKey == null){
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body("Idempotency-Key header is required");
        }


        String cardNumber = request.card().number();
        String last4 = cardNumber.substring(cardNumber.length() - 4);

        String requestHash = computeRequestHash(request);
        String replayIdempotencyKey = idempotencyKey;

        // Retry the bank if this key belongs to a payment left pending by a prior failure.
        ResponseEntity<String> replay = handleIdempotencyReplay(idempotencyKey, requestHash, stored -> {
            var paymentOpt = paymentRepository.findById(stored.getPaymentId());
            if (paymentOpt.isPresent()
                    && canApply(paymentOpt.get(), PaymentEvent.AUTHORIZE)
                    && paymentOpt.get().getAuthorizationId() == null) {
                // Recovery path: previous bank call failed, try again with same bank idempotency key
                    return attemptBankAuthorization(paymentOpt.get(), request, replayIdempotencyKey, requestHash);
            }

            return storedIdempotencyResponse(stored);
        });
        if (replay != null) {
            return replay;
        }

        // 2. Check for existing payment for this orderId
        var existingPayment = paymentRepository.findByOrderId(request.orderId());
        if (existingPayment.isPresent()) {
            PaymentModel existing = existingPayment.get();

            // Recovery path: pending payment with no bank authorization - retry the bank
            if (canApply(existing, PaymentEvent.AUTHORIZE)
                    && existing.getAuthorizationId() == null) {
               // despite the new idem key, this is fine because the bank authorization uses the payment Id for the idem key and orderId has only one paymentId attached to it
                return attemptBankAuthorization(existing, request, idempotencyKey, requestHash);
            }

            // Order already has a resolved payment
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("Order already has a payment: " + request.orderId());
        }

        // 3. It's a new payment
        PaymentModel payment = new PaymentModel(request.orderId(), request.customerId(), request.amount(), last4);
        try {
            paymentRepository.save(payment);
        } catch (DataIntegrityViolationException e) {
            // Race: a concurrent request inserted the same orderId
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("Order already has a payment: " + request.orderId());
        }

        return attemptBankAuthorization(payment, request, idempotencyKey, requestHash);
    }


    private ResponseEntity<String> attemptBankAuthorization(
            PaymentModel payment,
            CardPaymentRequest request,
            String idempotencyKey,
            String requestHash) {

        // Tag the payment as having a bank call in flight before calling the bank.
        // Saved immediately so transient bank failures (caught below) commit the
        // flag with the payment, allowing RecoveryService to retry on startup.
        bankCallTracker.markInFlight(payment, "AUTHORIZE");

        nextState(payment, PaymentEvent.AUTHORIZE);

        BankAuthorizationRequest bankRequest = new BankAuthorizationRequest(
                request.card().number(),
                request.card().cvv(),
                request.card().expMonth(),
                request.card().expYear(),
                request.amount()
        );
        // Same bank idempotency key on every retry so the bank won't double-charge
        String bankIdempotencyKey = "gw-auth-" + payment.getId();

        try {
            BankAuthorizationResponse bankResponse = bankClient.authorize(bankRequest, bankIdempotencyKey);
            payment.authorize(bankResponse.getAuthorizationId());
            bankCallTracker.clearInFlight(payment);

            String response = """
                    {
                        "paymentReference": "%s"
                    }
                    """.formatted(payment.getId());

            saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(), response, HttpStatus.OK.value());

            return ResponseEntity.ok(response);

        } catch (BankException e) {
            if (e.isTransientFailure()) {
                // Keep bankCallPending=true so startup recovery can retry
                paymentRepository.save(payment);

                // Store the 503 so the idempotency key is not lost
                saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(),
                        "Bank is temporarily unavailable. Please retry later.",
                        HttpStatus.SERVICE_UNAVAILABLE.value());

                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body("Bank is temporarily unavailable. Please retry later.");
            }

            payment.decline();
            bankCallTracker.clearInFlight(payment);

            saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(),
                    "Bank declined authorization: " + e.getMessage(),
                    HttpStatus.BAD_REQUEST.value());

            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body("Bank declined authorization: " + e.getMessage());
        }
    }

    private void saveIdempotencyRecord(String key, String requestHash, String paymentId,
                                       String responseBody, int statusCode) {
        try {
            IdempotencyModel idem = new IdempotencyModel(key, requestHash, paymentId);
            idem.setResponseBody(responseBody);
            idem.setStatusCode(statusCode);
            idempotencyRepository.save(idem);
        } catch (DataIntegrityViolationException e) {
            // Record already exists (e.g. from a previous failed attempt). Update it.
            var winner = idempotencyRepository.findById(key);
            if (winner.isPresent()) {
                IdempotencyModel stored = winner.get();
                stored.setResponseBody(responseBody);
                stored.setStatusCode(statusCode);
                idempotencyRepository.save(stored);
            }
        }
    }

    private ResponseEntity<String> handleIdempotencyReplay(
            String idempotencyKey,
            String requestHash,
            Function<IdempotencyModel, ResponseEntity<String>> replayHandler) {
        var existingIdem = idempotencyRepository.findById(idempotencyKey);
        if (existingIdem.isPresent()) {
            IdempotencyModel stored = existingIdem.get();
            if (!stored.getRequestHash().equals(requestHash)) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body("Idempotency key reused with a different request body");
            }
            return replayHandler.apply(stored);
        }
        return null;
    }

    private ResponseEntity<String> storedIdempotencyResponse(IdempotencyModel stored) {
        int statusCode = stored.getStatusCode() != null ? stored.getStatusCode() : 200;
        return ResponseEntity.status(statusCode).body(stored.getResponseBody());
    }
    
    @GetMapping("/payments")
    public ResponseEntity<Iterable<PaymentModel>> getAllPayments() {
        Iterable<PaymentModel> payments = paymentRepository.findAll();
        return ResponseEntity.<Iterable<PaymentModel>>ok(payments);
    }

    @GetMapping("/payments/{orderId}")
    public ResponseEntity<?> getPaymentByOrderId(@PathVariable String orderId) {
        var payment = paymentRepository.findByOrderId(orderId);
        if (payment.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body("Payment not found for order: " + orderId);
        }

        return ResponseEntity.ok(payment.get());
    }

    @GetMapping("/payments/customer/{customerId}")
    public ResponseEntity<?> getPaymentsByCustomerId(
            @PathVariable String customerId,
            @PageableDefault(size = DEFAULT_PAGE_SIZE)
            @SortDefault.SortDefaults({
                    @SortDefault(sort = "createdAt", direction = Sort.Direction.DESC),
                    @SortDefault(sort = "id", direction = Sort.Direction.ASC)
            }) Pageable pageable) {

        //default max page size if it's greater than 100;
        if (pageable.getPageSize() > MAX_PAGE_SIZE) {
        pageable = PageRequest.of(
                pageable.getPageNumber(),
                MAX_PAGE_SIZE,
                pageable.getSort()
        );
    }


        Page<PaymentModel> paymentPage = paymentRepository.findByCustomerId(customerId, pageable);

        PaymentHistoryPage response = new PaymentHistoryPage(
                paymentPage.getContent(),
                paymentPage.getNumber(),
                paymentPage.getSize(),
                paymentPage.getPageable().getOffset(),
                paymentPage.getTotalElements(),
                paymentPage.getTotalPages(),
                paymentPage.hasNext());

        return ResponseEntity.ok(response);
    }

    private record PaymentHistoryPage(
            List<PaymentModel> payments,
            int page,
            int size,
            long offset,
            long totalItems,
            int totalPages,
            boolean hasNext) {
    }

    @PostMapping("/payments/{paymentReference}/capture")
    @Transactional
    public ResponseEntity<String> capturePayment(
            @PathVariable String paymentReference,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {

        //temp used for testing purposes
        final String resolvedIdempotencyKey = resolveIdempotencyKey(idempotencyKey);
        if(resolvedIdempotencyKey == null){
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body("Idempotency-Key header is required");
        }

        var paymentOpt = paymentRepository.findById(paymentReference);
        if (paymentOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body("Payment not found: " + paymentReference);
        }

        PaymentModel payment = paymentOpt.get();

        String requestHash = computeCaptureRequestHash(payment);

        
        ResponseEntity<String> replay = handleIdempotencyReplay(
                resolvedIdempotencyKey, requestHash, stored -> {
                    if (stored.getStatusCode() != null
                            && stored.getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE.value()
                            && canApply(payment, PaymentEvent.CAPTURE)) {
                        return attemptBankCapture(payment, resolvedIdempotencyKey, requestHash);
                    }
                    return storedIdempotencyResponse(stored);
                });
        if (replay != null) {
            return replay;
        }

        if (!canApply(payment, PaymentEvent.CAPTURE)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("Payment " + paymentReference + " is not authorized (status: " + payment.getStatus() + ")");
        }

        return attemptBankCapture(payment, resolvedIdempotencyKey, requestHash);
    }

    @PostMapping("/payments/{paymentReference}/void")
    @Transactional
    public ResponseEntity<String> voidPayment(
            @PathVariable String paymentReference,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {

 final String resolvedIdempotencyKey = resolveIdempotencyKey(idempotencyKey);
        if(resolvedIdempotencyKey == null){
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body("Idempotency-Key header is required");
        }

        var paymentOpt = paymentRepository.findById(paymentReference);
        if (paymentOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body("Payment not found: " + paymentReference);
        }

        PaymentModel payment = paymentOpt.get();

        String requestHash = computeVoidRequestHash(payment);

        ResponseEntity<String> replay = handleIdempotencyReplay(
                resolvedIdempotencyKey, requestHash, stored -> {
                    if (stored.getStatusCode() != null
                            && stored.getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE.value()
                            && canApply(payment, PaymentEvent.VOID)) {
                        return attemptBankVoid(payment, resolvedIdempotencyKey, requestHash);
                    }
                    return storedIdempotencyResponse(stored);
                });
        if (replay != null) {
            return replay;
        }

        if (!canApply(payment, PaymentEvent.VOID)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("Payment " + paymentReference + " is not authorized (status: " + payment.getStatus() + ")");
        }

        return attemptBankVoid(payment, resolvedIdempotencyKey, requestHash);
    }

    @PostMapping("/payments/{paymentReference}/refund")
    @Transactional
    public ResponseEntity<String> refundPayment(
            @PathVariable String paymentReference,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {

        final String resolvedIdempotencyKey = resolveIdempotencyKey(idempotencyKey);
        if(resolvedIdempotencyKey == null){
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body("Idempotency-Key header is required");
        }
        
        var paymentOpt = paymentRepository.findById(paymentReference);
        if (paymentOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body("Payment not found: " + paymentReference);
        }

        PaymentModel payment = paymentOpt.get();
        String requestHash = computeRefundRequestHash(payment);

        ResponseEntity<String> replay = handleIdempotencyReplay(resolvedIdempotencyKey, requestHash, stored -> {
            if (stored.getStatusCode() != null
                    && stored.getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE.value()
                    && canApply(payment, PaymentEvent.REFUND)) {
                return attemptBankRefund(payment, resolvedIdempotencyKey, requestHash);
            }
            return storedIdempotencyResponse(stored);
        });
        if (replay != null) {
            return replay;
        }

        if (!canApply(payment, PaymentEvent.REFUND)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("Payment " + paymentReference + " is not captured (status: " + payment.getStatus() + ")");
        }

        return attemptBankRefund(payment, resolvedIdempotencyKey, requestHash);
    }

    private ResponseEntity<String> attemptBankCapture(
            PaymentModel payment,
            String idempotencyKey,
            String requestHash) {

        // Tag the payment as having a bank call in flight before calling the bank.
        bankCallTracker.markInFlight(payment, "CAPTURE");

        nextState(payment, PaymentEvent.CAPTURE);

        BankCaptureRequest bankRequest = new BankCaptureRequest(
                payment.getAuthorizationId(),
                payment.getAmount()
        );
        String bankIdempotencyKey = "gw-cap-" + payment.getId();

        try {
            BankCaptureResponse bankResponse = bankClient.capture(bankRequest, bankIdempotencyKey);
            payment.capture(bankResponse.getCaptureId());
            bankCallTracker.clearInFlight(payment);

            String response = """
                    {
                        "paymentReference": "%s",
                        "captureId": "%s"
                    }
                    """.formatted(payment.getId(), bankResponse.getCaptureId());

            saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(), response, HttpStatus.OK.value());

            return ResponseEntity.ok(response);

        } catch (BankException e) {
            if (e.isTransientFailure()) {
                // Keep bankCallPending=true so startup recovery can retry
                paymentRepository.save(payment);

                saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(),
                        "Bank is temporarily unavailable. Please retry later.",
                        HttpStatus.SERVICE_UNAVAILABLE.value());

                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body("Bank is temporarily unavailable. Please retry later.");
            }

            // Permanent failure - keep as AUTHORIZED
            bankCallTracker.clearInFlight(payment);

            saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(),
                    "Bank declined capture: " + e.getMessage(),
                    HttpStatus.BAD_REQUEST.value());

            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body("Bank declined capture: " + e.getMessage());
        }
    }

    private ResponseEntity<String> attemptBankVoid(
            PaymentModel payment,
            String idempotencyKey,
            String requestHash) {

        // Tag the payment as having a bank call in flight before calling the bank.
        bankCallTracker.markInFlight(payment, "VOID");

        nextState(payment, PaymentEvent.VOID);

        BankVoidRequest bankRequest = new BankVoidRequest(
                payment.getAuthorizationId()
        );
        String bankIdempotencyKey = "gw-void-" + payment.getId();

        try {
            BankVoidResponse bankResponse = bankClient.voidAuthorization(bankRequest, bankIdempotencyKey);
            payment.voidPayment(bankResponse.getVoidId());
            bankCallTracker.clearInFlight(payment);

            String response = """
                    {
                        "paymentReference": "%s",
                        "voidId": "%s"
                    }
                    """.formatted(payment.getId(), bankResponse.getVoidId());

            saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(), response, HttpStatus.OK.value());

            return ResponseEntity.ok(response);

        } catch (BankException e) {
            if (e.isTransientFailure()) {
                // Keep bankCallPending=true so startup recovery can retry
                paymentRepository.save(payment);

                saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(),
                        "Bank is temporarily unavailable. Please retry later.",
                        HttpStatus.SERVICE_UNAVAILABLE.value());

                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body("Bank is temporarily unavailable. Please retry later.");
            }

            // Permanent failure - keep as AUTHORIZED
            bankCallTracker.clearInFlight(payment);

            saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(),
                    "Bank declined void: " + e.getMessage(),
                    HttpStatus.BAD_REQUEST.value());

            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body("Bank declined void: " + e.getMessage());
        }
    }

    private ResponseEntity<String> attemptBankRefund(
            PaymentModel payment,
            String idempotencyKey,
            String requestHash) {

        // Tag the payment as having a bank call in flight before calling the bank.
        bankCallTracker.markInFlight(payment, "REFUND");

        nextState(payment, PaymentEvent.REFUND);

        BankRefundRequest bankRequest = new BankRefundRequest(
                payment.getCaptureId(),
                payment.getAmount()
        );
        String bankIdempotencyKey = "gw-refund-" + payment.getId();

        try {
            BankRefundResponse bankResponse = bankClient.refund(bankRequest, bankIdempotencyKey);
            payment.refund(bankResponse.getRefundId());
            bankCallTracker.clearInFlight(payment);

            String response = """
                    {
                        "paymentReference": "%s",
                        "refundId": "%s"
                    }
                    """.formatted(payment.getId(), bankResponse.getRefundId());

            saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(), response, HttpStatus.OK.value());
            return ResponseEntity.ok(response);

        } catch (BankException e) {
            if (e.isTransientFailure()) {
                // Keep bankCallPending=true so startup recovery can retry
                paymentRepository.save(payment);

                saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(),
                        "Bank is temporarily unavailable. Please retry later.",
                        HttpStatus.SERVICE_UNAVAILABLE.value());

                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body("Bank is temporarily unavailable. Please retry later.");
            }

            // Permanent failure - keep as CAPTURED
            bankCallTracker.clearInFlight(payment);

            saveIdempotencyRecord(idempotencyKey, requestHash, payment.getId(),
                    "Bank declined refund: " + e.getMessage(),
                    HttpStatus.BAD_REQUEST.value());

            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body("Bank declined refund: " + e.getMessage());
        }
    }

    private boolean canApply(PaymentModel payment, PaymentEvent event) {
        try {
            nextState(payment, event);
            return true;
        } catch (InvalidTransitionException e) {
            return false;
        }
    }

    private PaymentModel.PaymentStatus nextState(PaymentModel payment, PaymentEvent event) {
        PaymentModel.PaymentStatus current = stateOf(payment);
        try {
            return paymentStateMachine.next(current, event);
        } catch (InvalidTransitionException e) {
            String action = event.name().toLowerCase(Locale.ROOT);
            throw new InvalidTransitionException(current, event, e.getAllowedEvents(),
                    "Cannot " + action + " payment " + payment.getId()
                            + " with status " + payment.getStatus());
        }
    }

    private PaymentModel.PaymentStatus stateOf(PaymentModel payment) {
        return payment.getStatus();
    }

    private String computeCaptureRequestHash(PaymentModel payment) {
        return payment.getId() + "|capture|" + payment.getAmount();
    }

    private String computeVoidRequestHash(PaymentModel payment) {
        return payment.getId() + "|void|";
    }

    private String computeRefundRequestHash(PaymentModel payment) {
        return payment.getId() + "|refund|" + payment.getCaptureId() + "|" + payment.getAmount();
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

    private String resolveIdempotencyKey(String key) {
        if (key != null && !key.isBlank()) {
            return key;
        }
            if (AUTO_GENERATE_IDEMPOTENCY_KEY) {
                return generateTempIdempotencyKey();
            } else {
                return null;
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
    @Min(2020) int expYear,
    @NotBlank @Size(min = 3, max =3) String cvv
) {}

    // Accept card details, amount, `order_id`, `customer_id`. Return payment reference.
}
