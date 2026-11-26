package com.complex.gateway.controllers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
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
import org.springframework.http.MediaType;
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
import com.complex.gateway.error.ApiError;
import com.complex.gateway.model.IdempotencyModel;
import com.complex.gateway.model.PaymentModel;
import com.complex.gateway.repository.IdempotencyRepository;
import com.complex.gateway.repository.PaymentRepository;
import com.complex.gateway.statemachine.PaymentEvent;
import com.complex.gateway.statemachine.PaymentStateMachine;
import com.complex.gateway.recovery.BankCallTracker;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springdoc.core.annotations.ParameterObject;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@RestController 
@RequestMapping("/api")
@Tag(name = "Payments", description = "Payment lifecycle operations")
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
    @Operation(
            summary = "Authorize a payment",
            description = "Creates a payment receipt and asks the bank to authorize the card. Amounts are in cents. "
                    + "Supply an Idempotency-Key to safely retry the request."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Payment authorized",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = CreatePaymentResponse.class))),
            @ApiResponse(responseCode = "400", description = "Invalid request, missing idempotency key, or bank decline",
                    content = {
                            @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class)),
                            @Content(mediaType = "text/plain", schema = @Schema(type = "string"))
                    }),
            @ApiResponse(responseCode = "409", description = "Idempotency key conflict or order already has a payment",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "503", description = "Bank unavailable; retry with the same idempotency key",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string")))
    })
    public ResponseEntity<String> postPayments(
            @Valid @RequestBody CardPaymentRequest request,
            @Parameter(description = "Unique key used to safely retry this operation", required = true,
                    schema = @Schema(example = "order-123-authorize"))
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
                    && paymentStateMachine.canApply(paymentOpt.get().getStatus(), PaymentEvent.AUTHORIZE)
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
            if (paymentStateMachine.canApply(existing.getStatus(), PaymentEvent.AUTHORIZE)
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

        //persists db for crash recovery        
        bankCallTracker.markInFlight(payment, "AUTHORIZE");

        paymentStateMachine.next(payment.getStatus(), PaymentEvent.AUTHORIZE);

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

            return jsonResponse(response);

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
        return ResponseEntity.status(statusCode)
                .contentType(statusCode == HttpStatus.OK.value()
                        ? MediaType.APPLICATION_JSON
                        : MediaType.TEXT_PLAIN)
                .body(stored.getResponseBody());
    }

    private ResponseEntity<String> jsonResponse(String body) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }
    
    @GetMapping("/payments")
    @Operation(summary = "List payment receipts", description = "Returns all payment receipts.")
    @ApiResponse(responseCode = "200", description = "Payment receipts",
            content = @Content(mediaType = "application/json",
                    array = @ArraySchema(schema = @Schema(implementation = PaymentModel.class))))
    public ResponseEntity<Iterable<PaymentModel>> getAllPayments() {
        Iterable<PaymentModel> payments = paymentRepository.findAll();
        return ResponseEntity.<Iterable<PaymentModel>>ok(payments);
    }

    @GetMapping("/payments/{orderId}")
    @Operation(summary = "Get payment by order", description = "Returns the payment receipt associated with an order ID.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Payment receipt",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = PaymentModel.class))),
            @ApiResponse(responseCode = "404", description = "No payment exists for this order",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string")))
    })
    public ResponseEntity<?> getPaymentByOrderId(
            @Parameter(description = "Order identifier", example = "order-123")
            @PathVariable String orderId) {
        var payment = paymentRepository.findByOrderId(orderId);
        if (payment.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body("Payment not found for order: " + orderId);
        }

        return ResponseEntity.ok(payment.get());
    }

    @GetMapping("/payments/customer/{customerId}")
    @Operation(summary = "List customer payments",
            description = "Returns a page of payment receipts for the customer. Page size defaults to 20 and is capped at 100.")
    @ApiResponse(responseCode = "200", description = "Paged payment history",
            content = @Content(mediaType = "application/json",
                    schema = @Schema(implementation = PaymentHistoryPage.class)))
    public ResponseEntity<?> getPaymentsByCustomerId(
            @Parameter(description = "Customer identifier", example = "customer-456")
            @PathVariable String customerId,
            @PageableDefault(size = DEFAULT_PAGE_SIZE)
            @SortDefault.SortDefaults({
                    @SortDefault(sort = "createdAt", direction = Sort.Direction.DESC),
                    @SortDefault(sort = "id", direction = Sort.Direction.ASC)
            }) @ParameterObject Pageable pageable) {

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

    @Schema(description = "A page of payment receipts and pagination information")
    public record PaymentHistoryPage(
            @Schema(description = "Payment receipts in this page")
            List<PaymentModel> payments,
            @Schema(description = "Zero-based page number")
            int page,
            @Schema(description = "Number of receipts returned")
            int size,
            @Schema(description = "Zero-based index of the first receipt")
            long offset,
            @Schema(description = "Total number of matching receipts")
            long totalItems,
            @Schema(description = "Total number of pages")
            int totalPages,
            @Schema(description = "Whether another page is available")
            boolean hasNext) {
    }

    @PostMapping("/payments/{paymentReference}/capture")
    @Transactional
    @Operation(summary = "Capture an authorized payment",
            description = "Captures the full amount of a payment currently in AUTHORIZED state.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Payment captured",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = CapturePaymentResponse.class))),
            @ApiResponse(responseCode = "400", description = "Missing idempotency key or bank declined the capture",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "404", description = "Payment reference not found",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "409", description = "Payment is not in AUTHORIZED state",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "503", description = "Bank unavailable; retry with the same idempotency key",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string")))
    })
    public ResponseEntity<String> capturePayment(
            @Parameter(description = "Gateway payment reference", example = "pay_123abc")
            @PathVariable String paymentReference,
            @Parameter(description = "Unique key used to safely retry this operation", required = true,
                    schema = @Schema(example = "payment-123-capture"))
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
                            && paymentStateMachine.canApply(payment.getStatus(), PaymentEvent.CAPTURE)) {
                        return attemptBankCapture(payment, resolvedIdempotencyKey, requestHash);
                    }
                    return storedIdempotencyResponse(stored);
                });
        if (replay != null) {
            return replay;
        }

        if (!paymentStateMachine.canApply(payment.getStatus(), PaymentEvent.CAPTURE)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("Payment " + paymentReference + " is not authorized (status: " + payment.getStatus() + ")");
        }

        return attemptBankCapture(payment, resolvedIdempotencyKey, requestHash);
    }

    @PostMapping("/payments/{paymentReference}/void")
    @Transactional
    @Operation(summary = "Void an authorized payment",
            description = "Voids the authorization and releases the hold. The payment must be in AUTHORIZED state.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Payment voided",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = VoidPaymentResponse.class))),
            @ApiResponse(responseCode = "400", description = "Missing idempotency key or bank declined the void",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "404", description = "Payment reference not found",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "409", description = "Payment is not in AUTHORIZED state",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "503", description = "Bank unavailable; retry with the same idempotency key",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string")))
    })
    public ResponseEntity<String> voidPayment(
            @Parameter(description = "Gateway payment reference", example = "pay_123abc")
            @PathVariable String paymentReference,
            @Parameter(description = "Unique key used to safely retry this operation", required = true,
                    schema = @Schema(example = "payment-123-void"))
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
                            && paymentStateMachine.canApply(payment.getStatus(), PaymentEvent.VOID)) {
                        return attemptBankVoid(payment, resolvedIdempotencyKey, requestHash);
                    }
                    return storedIdempotencyResponse(stored);
                });
        if (replay != null) {
            return replay;
        }

        if (!paymentStateMachine.canApply(payment.getStatus(), PaymentEvent.VOID)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("Payment " + paymentReference + " is not authorized (status: " + payment.getStatus() + ")");
        }

        return attemptBankVoid(payment, resolvedIdempotencyKey, requestHash);
    }

    @PostMapping("/payments/{paymentReference}/refund")
    @Transactional
    @Operation(summary = "Refund a captured payment",
            description = "Refunds the full amount of a payment currently in CAPTURED state.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Payment refunded",
                    content = @Content(mediaType = "application/json",
                            schema = @Schema(implementation = RefundPaymentResponse.class))),
            @ApiResponse(responseCode = "400", description = "Missing idempotency key or bank declined the refund",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "404", description = "Payment reference not found",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "409", description = "Payment is not in CAPTURED state",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string"))),
            @ApiResponse(responseCode = "503", description = "Bank unavailable; retry with the same idempotency key",
                    content = @Content(mediaType = "text/plain", schema = @Schema(type = "string")))
    })
    public ResponseEntity<String> refundPayment(
            @Parameter(description = "Gateway payment reference", example = "pay_123abc")
            @PathVariable String paymentReference,
            @Parameter(description = "Unique key used to safely retry this operation", required = true,
                    schema = @Schema(example = "payment-123-refund"))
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
                    && paymentStateMachine.canApply(payment.getStatus(), PaymentEvent.REFUND)) {
                return attemptBankRefund(payment, resolvedIdempotencyKey, requestHash);
            }
            return storedIdempotencyResponse(stored);
        });
        if (replay != null) {
            return replay;
        }

        if (!paymentStateMachine.canApply(payment.getStatus(), PaymentEvent.REFUND)) {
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

        paymentStateMachine.next(payment.getStatus(), PaymentEvent.CAPTURE);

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

            return jsonResponse(response);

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

        paymentStateMachine.next(payment.getStatus(), PaymentEvent.VOID);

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

            return jsonResponse(response);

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

        paymentStateMachine.next(payment.getStatus(), PaymentEvent.REFUND);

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

            return jsonResponse(response);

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
    
    @Schema(description = "Card and order data used to create a payment authorization")
    public record CardPaymentRequest(

        @Schema(description = "Card details; the full card number is not stored by the gateway")
        @Valid @NotNull CardDetails card,

        @Schema(description = "Amount in US cents", example = "5000")
        @NotNull (message = "Payment amount is required")
        Integer amount,

        @Schema(description = "Unique order identifier", example = "order-123")
        @NotBlank(message = "order Id is required")
        String orderId,

        @Schema(description = "Customer identifier", example = "customer-456")
        @NotBlank (message = "customerId is missing")
        String customerId

    ) {}

    //Only visa is support hence cvv size only 3 (Amex is unsupported and uses 4)
    @Schema(description = "Payment card details")
    public record CardDetails(
    @Schema(description = "Primary account number", example = "4111111111111111")
    @NotBlank String number,
    @Schema(description = "Card expiry month", example = "12", minimum = "1", maximum = "12")
    @Min(1) @Max(12) int expMonth,
    @Schema(description = "Four-digit card expiry year", example = "2030", minimum = "2020")
    @Min(2020) int expYear,
    @Schema(description = "Three-digit card security code", example = "123", minLength = 3, maxLength = 3)
    @NotBlank @Size(min = 3, max =3) String cvv
) {}

    @Schema(description = "Payment reference returned after authorization")
    public record CreatePaymentResponse(
            @Schema(description = "Gateway-generated payment reference", example = "pay_123abc")
            String paymentReference) {}

    @Schema(description = "Confirmation that a payment was captured")
    public record CapturePaymentResponse(
            @Schema(description = "Gateway payment reference", example = "pay_123abc")
            String paymentReference,
            @Schema(description = "Bank capture reference", example = "cap_456def")
            String captureId) {}

    @Schema(description = "Confirmation that an authorization was voided")
    public record VoidPaymentResponse(
            @Schema(description = "Gateway payment reference", example = "pay_123abc")
            String paymentReference,
            @Schema(description = "Bank void reference", example = "void_456def")
            String voidId) {}

    @Schema(description = "Confirmation that a captured payment was refunded")
    public record RefundPaymentResponse(
            @Schema(description = "Gateway payment reference", example = "pay_123abc")
            String paymentReference,
            @Schema(description = "Bank refund reference", example = "ref_456def")
            String refundId) {}

    // Accept card details, amount, `order_id`, `customer_id`. Return payment reference.
}
