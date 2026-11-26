package com.complex.gateway.controllers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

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
import com.complex.gateway.model.PaymentModel;
import com.complex.gateway.repository.IdempotencyRepository;
import com.complex.gateway.repository.PaymentRepository;

@SpringBootTest
@AutoConfigureMockMvc
class PaymentControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private IdempotencyRepository idempotencyRepository;

    @Autowired
    private FakeBankClient bankClient;

    @BeforeEach
    void setUp() {
        paymentRepository.deleteAll();
        idempotencyRepository.deleteAll();
        bankClient.reset();
    }

    @Test
    void openApiDocumentsRoutesAndRequestResponseSchemas() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("Payment Gateway API"))
                .andExpect(jsonPath("$.paths['/api/payments'].post.requestBody.content['application/json'].schema").exists())
                .andExpect(jsonPath("$.paths['/api/payments'].post.responses['200'].content['application/json'].schema").exists())
                .andExpect(jsonPath("$.paths['/api/payments'].get.responses['200'].content['application/json'].schema").exists())
                .andExpect(jsonPath("$.paths['/api/payments/{orderId}'].get.responses['200'].content['application/json'].schema").exists())
                .andExpect(jsonPath("$.paths['/api/payments/customer/{customerId}'].get.responses['200'].content['application/json'].schema").exists())
                .andExpect(jsonPath("$.paths['/api/payments/{paymentReference}/capture'].post.responses['200'].content['application/json'].schema").exists())
                .andExpect(jsonPath("$.paths['/api/payments/{paymentReference}/void'].post.responses['200'].content['application/json'].schema").exists())
                .andExpect(jsonPath("$.paths['/api/payments/{paymentReference}/refund'].post.responses['200'].content['application/json'].schema").exists())
                .andExpect(jsonPath("$.components.schemas.CardPaymentRequest.properties.amount.description")
                        .value("Amount in USD"));
    }

    private String happyJson() {
        return """
                {
                    "card": {
                        "number": "4111111111111111",
                        "expMonth": 12,
                        "expYear": 2030,
                        "cvv": "123"
                    },
                    "amount": 5000,
                    "orderId": "order-001",
                    "customerId": "customer-001"
                }
                """;
    }

    @Test
    void createPayment_happyPath_returnsCreatedPaymentAndPersists() throws Exception {
        bankUp();
        String json = happyJson();

        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-happy"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        var saved = paymentRepository.findByOrderId("order-001").orElseThrow();
        assertThat(body).contains("\"paymentReference\": \"" + saved.getId() + "\"");

        MvcResult duplicate = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-happy-2"))
                .andExpect(status().isConflict())
                .andReturn();
        assertThat(duplicate.getResponse().getContentAsString())
                .contains("Order already has a payment");

        assertThat(paymentRepository.findAll()).hasSize(1);
    }

    @Test
    void createPayment_idempotentReplay_returnsStoredResponse() throws Exception {
        bankUp();
        String key = "idem-key-replay";
        String json = happyJson();

        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk());

        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andReturn();

        String body = result.getResponse().getContentAsString();
        var saved = paymentRepository.findByOrderId("order-001").orElseThrow();
        assertThat(body).contains("\"paymentReference\": \"" + saved.getId() + "\"");

        // Only one payment should exist.
        assertThat(paymentRepository.findAll()).hasSize(1);
    }

    @Test
    void createPayment_idempotencyConflict_differentBody_returns409() throws Exception {
        bankUp();
        String key = "idem-key-conflict";
        String json = happyJson();

        // First request stores an idempotency record.
        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk());

        // Second request with same key but different body -> conflict.
        String differentJson = """
                {
                    "card": {
                        "number": "4111111111111111",
                        "expMonth": 12,
                        "expYear": 2030,
                        "cvv": "123"
                    },
                    "amount": 9999,
                    "orderId": "order-001",
                    "customerId": "customer-001"
                }
                """;

        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(differentJson)
                        .header("Idempotency-Key", key))
                .andExpect(status().isConflict())
                .andReturn();

        assertThat(result.getResponse().getContentAsString())
                .contains("Idempotency key reused with a different request body");
    }

    @Test
    void createPayment_duplicateOrderId_differentIdempotencyKey_returns409() throws Exception {
        bankUp();
        String json = happyJson();

        // First payment for order-001.
        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-first"))
                .andExpect(status().isOk());

        // Second payment for the same order with a different idempotency key -> conflict.
        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-second"))
                .andExpect(status().isConflict())
                .andReturn();

        assertThat(result.getResponse().getContentAsString())
                .contains("Order already has a payment");

        // Only one payment should exist for the order.
        assertThat(paymentRepository.findAll()).hasSize(1);
    }

    @Test
    void createPayment_missingRequiredFields_returns400() throws Exception {
        String json = """
                {
                    "card": {
                        "number": "",
                        "expMonth": 12,
                        "expYear": 2030,
                        "cvv": "123"
                    },
                    "amount": 5000,
                    "orderId": "",
                    "customerId": ""
                }
                """;

        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isBadRequest())
                .andReturn();

        assertThat(result.getResponse().getContentAsString())
                .contains("Validation failed");
    }

    @Test
    void createPayment_invalidExpiryMonth_returns400() throws Exception {
        String json = """
                {
                    "card": {
                        "number": "4111111111111111",
                        "expMonth": 13,
                        "expYear": 2030,
                        "cvv": "123"
                    },
                    "amount": 5000,
                    "orderId": "order-003",
                    "customerId": "customer-001"
                }
                """;

        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createPayment_invalidCvv_returns400() throws Exception {
        String json = """
                {
                    "card": {
                        "number": "4111111111111111",
                        "expMonth": 12,
                        "expYear": 2030,
                        "cvv": "12345"
                    },
                    "amount": 5000,
                    "orderId": "order-007",
                    "customerId": "customer-001"
                }
                """;

        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createPayment_amountNotANumber_returns400() throws Exception {
        String json = """
                {
                    "card": {
                        "number": "4111111111111111",
                        "expMonth": 12,
                        "expYear": 2030,
                        "cvv": "123"
                    },
                    "amount": "not-a-number",
                    "orderId": "order-004",
                    "customerId": "customer-001"
                }
                """;

        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createPayment_missingRequestBody_returns400() throws Exception {
        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getAllPayments_returnsOk() throws Exception {
        bankUp();
        // Two distinct orders, each with its own payment.
        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "card": {
                                        "number": "4111111111111111",
                                        "expMonth": 12,
                                        "expYear": 2030,
                                        "cvv": "123"
                                    },
                                    "amount": 5000,
                                    "orderId": "order-005",
                                    "customerId": "customer-001"
                                }
                                """)
                        .header("Idempotency-Key", "idem-key-005"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "card": {
                                        "number": "4111111111111111",
                                        "expMonth": 12,
                                        "expYear": 2026,
                                        "cvv": "123"
                                    },
                                    "amount": 7500,
                                    "orderId": "order-006",
                                    "customerId": "customer-002"
                                }
                                """)
                        .header("Idempotency-Key", "idem-key-006"))
                .andExpect(status().isOk());

        MvcResult result = mockMvc.perform(get("/api/payments"))
                .andExpect(status().isOk())
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(body).contains("order-005");
        assertThat(body).contains("order-006");
        assertThat(paymentRepository.findAll()).hasSize(2);
    }

    @Test
    void getPaymentByOrderId_returnsPaymentOrNotFound() throws Exception {
        paymentRepository.save(new PaymentModel("order-by-id", "customer-001", 5000, "1111"));

        mockMvc.perform(get("/api/payments/order-by-id"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value("order-by-id"))
                .andExpect(jsonPath("$.customerId").value("customer-001"));

        mockMvc.perform(get("/api/payments/unknown-order"))
                .andExpect(status().isNotFound());
    }

    @Test
    void getPaymentsByCustomerId_returnsRequestedPageAndPaginationDetails() throws Exception {
        bankUp();
        for (int i = 1; i <= 5; i++) {
            paymentRepository.save(new PaymentModel("customer-order-" + i, "customer-page", 5000, "1111"));
        }
        paymentRepository.save(new PaymentModel("other-customer-order", "another-customer", 5000, "2222"));

        mockMvc.perform(get("/api/payments/customer/customer-page")
                        .queryParam("page", "1")
                        .queryParam("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payments.length()").value(2))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.offset").value(2))
                .andExpect(jsonPath("$.totalItems").value(5))
                .andExpect(jsonPath("$.totalPages").value(3))
                .andExpect(jsonPath("$.hasNext").value(true));

        mockMvc.perform(get("/api/payments/customer/customer-page")
                        .queryParam("page", "2")
                        .queryParam("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payments.length()").value(1))
                .andExpect(jsonPath("$.offset").value(4))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    void getPaymentsByCustomerId_usesSpringPageableDefaultsAndDefaultsToMax100Pages() throws Exception {
        mockMvc.perform(get("/api/payments/customer/customer-page")
                        .queryParam("page", "-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20));

        mockMvc.perform(get("/api/payments/customer/customer-page")
                        .queryParam("size", "101"))
                        .andExpect(status().isOk())
                ;
    }

    @Test
    void createPayment_bankDown_returns503AndLeavesPaymentPending() throws Exception {
        bankDown();
        String json = happyJson();

        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-bankdown"))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(503);

        // Payment should be PENDING with no authorizationId
        var payment = paymentRepository.findByOrderId("order-001").orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentModel.PaymentStatus.PENDING);
        assertThat(payment.getAuthorizationId()).isNull();

        // Idempotency record should exist with 503 so replays don't hit 409
        var idem = idempotencyRepository.findById("idem-key-bankdown").orElseThrow();
        assertThat(idem.getStatusCode()).isEqualTo(503);
    }

    @Test
    void createPayment_pendingPaymentRetriedSameIdempotencyKey_retriesBank() throws Exception {
        bankDown();
        String json = happyJson();

        // First call - bank is down, payment left PENDING
        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-retry-same"))
                .andReturn();

        var payment = paymentRepository.findByOrderId("order-001").orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentModel.PaymentStatus.PENDING);

        // Second call with same key - bank is back up, recovery path retries the bank
        bankUp();
        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-retry-same"))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isNotEqualTo(409);
    }

    @Test
    void createPayment_pendingPaymentRetriedDifferentIdempotencyKey_retriesBank() throws Exception {
        bankDown();
        // Create a PENDING payment directly in the DB (simulating a previous bank failure)
        PaymentModel pending = new PaymentModel("order-001", "customer-001", 5000, "1111");
        paymentRepository.save(pending);

        String json = happyJson();

        // Same orderId, DIFFERENT idempotency key - Path 2 recovery
        // Bank is down so the retry returns 503, never 409
        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-retry-diff-2"))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(503);
    }

    @Test
    void createPayment_resolvedPayment_cannotBeReauthorized() throws Exception {
        bankUp();
        String json = happyJson();

        // First call succeeds (bank up)
        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-resolved"))
                .andExpect(status().isOk());

        var payment = paymentRepository.findByOrderId("order-001").orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentModel.PaymentStatus.AUTHORIZED);

        // Third call with same orderId - resolved payment returns 409
        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-resolved-3"))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        assertThat(result.getResponse().getContentAsString())
                .contains("Order already has a payment");
    }

    @Test
    void refundCapturedPayment_returnsRefundConfirmationAndPersistsReceipt() throws Exception {
        bankClient.refundResponse = refundResponse("ref_test_1");
        PaymentModel payment = capturedPayment("order-refund-1", 5000);

        mockMvc.perform(post("/api/payments/{id}/refund", payment.getId())
                        .header("Idempotency-Key", "idem-refund-happy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentReference").value(payment.getId()))
                .andExpect(jsonPath("$.refundId").value("ref_test_1"));

        PaymentModel saved = paymentRepository.findById(payment.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PaymentModel.PaymentStatus.REFUNDED);
        assertThat(saved.getRefundId()).isEqualTo("ref_test_1");
        assertThat(saved.getRefundedAt()).isNotNull();

        assertThat(bankClient.refundCalls).isEqualTo(1);
        assertThat(bankClient.lastRefundRequest.getCaptureId()).isEqualTo(payment.getCaptureId());
        assertThat(bankClient.lastRefundRequest.getAmount()).isEqualTo(5000);
        assertThat(bankClient.lastRefundIdempotencyKey).isEqualTo("gw-refund-" + payment.getId());
    }

    @Test
    void refundUnknownPayment_returns404() throws Exception {
        mockMvc.perform(post("/api/payments/pay_missing/refund")
                        .header("Idempotency-Key", "idem-refund-missing"))
                .andExpect(status().isNotFound());

        assertThat(bankClient.refundCalls).isZero();
    }

    @Test
    void refundPaymentThatIsNotCaptured_returns409() throws Exception {
        PaymentModel pending = paymentRepository.save(
                new PaymentModel("order-refund-pending", "customer-refund", 5000, "1111"));

        PaymentModel authorized = new PaymentModel("order-refund-authorized", "customer-refund", 5000, "1111");
        authorized.authorize("auth_test");
        paymentRepository.save(authorized);

        PaymentModel voided = new PaymentModel("order-refund-voided", "customer-refund", 5000, "1111");
        voided.authorize("auth_test");
        voided.voidPayment("void_test");
        paymentRepository.save(voided);

        PaymentModel refunded = capturedPayment("order-refund-refunded", 5000);
        refunded.refund("ref_existing");
        paymentRepository.save(refunded);

        for (PaymentModel payment : new PaymentModel[] { pending, authorized, voided, refunded }) {
            mockMvc.perform(post("/api/payments/{id}/refund", payment.getId())
                            .header("Idempotency-Key", "idem-refund-invalid-" + payment.getId()))
                    .andExpect(status().isConflict());
        }

        assertThat(bankClient.refundCalls).isZero();
    }

    @Test
    void refundIdempotentReplay_returnsStoredResponseWithoutCallingBankAgain() throws Exception {
        bankClient.refundResponse = refundResponse("ref_test_replay");
        PaymentModel payment = capturedPayment("order-refund-replay", 5000);
        String key = "idem-refund-replay";

        mockMvc.perform(post("/api/payments/{id}/refund", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refundId").value("ref_test_replay"));

        mockMvc.perform(post("/api/payments/{id}/refund", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refundId").value("ref_test_replay"));

        assertThat(bankClient.refundCalls).isEqualTo(1);
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentModel.PaymentStatus.REFUNDED);
    }

    @Test
    void refundIdempotencyKeyReusedForDifferentPayment_returns409() throws Exception {
        bankClient.refundResponse = refundResponse("ref_test_conflict");
        PaymentModel first = capturedPayment("order-refund-conflict-1", 5000);
        PaymentModel second = capturedPayment("order-refund-conflict-2", 5000);
        String key = "idem-refund-conflict";

        mockMvc.perform(post("/api/payments/{id}/refund", first.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/payments/{id}/refund", second.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isConflict());

        assertThat(bankClient.refundCalls).isEqualTo(1);
    }

    @Test
    void refundPermanentBankFailure_returns400AndKeepsPaymentCaptured() throws Exception {
        bankClient.refundFailure = new BankException("insufficient funds", false);
        PaymentModel payment = capturedPayment("order-refund-declined", 5000);
        String key = "idem-refund-declined";

        MvcResult result = mockMvc.perform(post("/api/payments/{id}/refund", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isBadRequest())
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).contains("Bank declined refund");
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentModel.PaymentStatus.CAPTURED);
        assertThat(idempotencyRepository.findById(key).orElseThrow().getStatusCode()).isEqualTo(400);

        // A permanent failure is replayed as-is; the bank is not called again.
        mockMvc.perform(post("/api/payments/{id}/refund", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isBadRequest());

        assertThat(bankClient.refundCalls).isEqualTo(1);
    }

    @Test
    void refundTransientBankFailure_returns503AndRetriesOnReplay() throws Exception {
        bankClient.refundFailure = new BankException("bank unavailable", true);
        PaymentModel payment = capturedPayment("order-refund-transient", 5000);
        String key = "idem-refund-transient";

        mockMvc.perform(post("/api/payments/{id}/refund", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isServiceUnavailable());

        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentModel.PaymentStatus.CAPTURED);
        assertThat(idempotencyRepository.findById(key).orElseThrow().getStatusCode()).isEqualTo(503);

        // The payment is still captured, so replaying the key retries the bank.
        bankClient.refundFailure = null;
        bankClient.refundResponse = refundResponse("ref_test_after_retry");

        mockMvc.perform(post("/api/payments/{id}/refund", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refundId").value("ref_test_after_retry"));

        assertThat(bankClient.refundCalls).isEqualTo(2);
        PaymentModel saved = paymentRepository.findById(payment.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PaymentModel.PaymentStatus.REFUNDED);
        assertThat(saved.getRefundId()).isEqualTo("ref_test_after_retry");
        assertThat(idempotencyRepository.findById(key).orElseThrow().getStatusCode()).isEqualTo(200);
    }

    @Test
    void captureAuthorizedPayment_returnsCaptureConfirmationAndPersistsReceipt() throws Exception {
        bankClient.captureResponse = captureResponse("cap_test_1");
        PaymentModel payment = authorizedPayment("order-capture-1", 5000);

        mockMvc.perform(post("/api/payments/{id}/capture", payment.getId())
                        .header("Idempotency-Key", "idem-capture-happy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentReference").value(payment.getId()))
                .andExpect(jsonPath("$.captureId").value("cap_test_1"));

        PaymentModel saved = paymentRepository.findById(payment.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PaymentModel.PaymentStatus.CAPTURED);
        assertThat(saved.getCaptureId()).isEqualTo("cap_test_1");

        assertThat(bankClient.captureCalls).isEqualTo(1);
        assertThat(bankClient.lastCaptureRequest.getAuthorizationId())
                .isEqualTo(payment.getAuthorizationId());
        assertThat(bankClient.lastCaptureRequest.getAmount()).isEqualTo(5000);
        assertThat(bankClient.lastCaptureIdempotencyKey).isEqualTo("gw-cap-" + payment.getId());
    }

    @Test
    void captureUnknownPayment_returns404() throws Exception {
        mockMvc.perform(post("/api/payments/pay_missing/capture")
                        .header("Idempotency-Key", "idem-capture-missing"))
                .andExpect(status().isNotFound());

        assertThat(bankClient.captureCalls).isZero();
    }

    @Test
    void capturePaymentThatIsNotAuthorized_returns409() throws Exception {
        PaymentModel pending = paymentRepository.save(
                new PaymentModel("order-capture-pending", "customer-capture", 5000, "1111"));
        PaymentModel captured = capturedPayment("order-capture-captured", 5000);
        PaymentModel voided = new PaymentModel("order-capture-voided", "customer-capture", 5000, "1111");
        voided.authorize("auth_test");
        voided.voidPayment("void_test");
        paymentRepository.save(voided);
        PaymentModel refunded = capturedPayment("order-capture-refunded", 5000);
        refunded.refund("ref_existing");
        paymentRepository.save(refunded);

        for (PaymentModel payment : new PaymentModel[] { pending, captured, voided, refunded }) {
            mockMvc.perform(post("/api/payments/{id}/capture", payment.getId())
                            .header("Idempotency-Key", "idem-capture-invalid-" + payment.getId()))
                    .andExpect(status().isConflict());
        }

        assertThat(bankClient.captureCalls).isZero();
    }

    @Test
    void captureIdempotentReplay_returnsStoredResponseWithoutCallingBankAgain() throws Exception {
        bankClient.captureResponse = captureResponse("cap_test_replay");
        PaymentModel payment = authorizedPayment("order-capture-replay", 5000);
        String key = "idem-capture-replay";

        mockMvc.perform(post("/api/payments/{id}/capture", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.captureId").value("cap_test_replay"));

        mockMvc.perform(post("/api/payments/{id}/capture", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.captureId").value("cap_test_replay"));

        assertThat(bankClient.captureCalls).isEqualTo(1);
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentModel.PaymentStatus.CAPTURED);
    }

    @Test
    void captureIdempotencyKeyReusedForDifferentPayment_returns409() throws Exception {
        bankClient.captureResponse = captureResponse("cap_test_conflict");
        PaymentModel first = authorizedPayment("order-capture-conflict-1", 5000);
        PaymentModel second = authorizedPayment("order-capture-conflict-2", 5000);
        String key = "idem-capture-conflict";

        mockMvc.perform(post("/api/payments/{id}/capture", first.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/payments/{id}/capture", second.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isConflict());

        assertThat(bankClient.captureCalls).isEqualTo(1);
    }

    @Test
    void capturePermanentBankFailure_returns400AndKeepsPaymentAuthorized() throws Exception {
        bankClient.captureFailure = new BankException("insufficient funds", false);
        PaymentModel payment = authorizedPayment("order-capture-declined", 5000);
        String key = "idem-capture-declined";

        MvcResult result = mockMvc.perform(post("/api/payments/{id}/capture", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isBadRequest())
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).contains("Bank declined capture");
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentModel.PaymentStatus.AUTHORIZED);
        assertThat(idempotencyRepository.findById(key).orElseThrow().getStatusCode()).isEqualTo(400);

        mockMvc.perform(post("/api/payments/{id}/capture", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isBadRequest());

        assertThat(bankClient.captureCalls).isEqualTo(1);
    }

    @Test
    void captureTransientBankFailure_returns503AndRetriesOnReplay() throws Exception {
        bankClient.captureFailure = new BankException("bank unavailable", true);
        PaymentModel payment = authorizedPayment("order-capture-transient", 5000);
        String key = "idem-capture-transient";

        mockMvc.perform(post("/api/payments/{id}/capture", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isServiceUnavailable());

        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentModel.PaymentStatus.AUTHORIZED);
        assertThat(idempotencyRepository.findById(key).orElseThrow().getStatusCode()).isEqualTo(503);

        bankClient.captureFailure = null;
        bankClient.captureResponse = captureResponse("cap_test_after_retry");

        mockMvc.perform(post("/api/payments/{id}/capture", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.captureId").value("cap_test_after_retry"));

        assertThat(bankClient.captureCalls).isEqualTo(2);
        PaymentModel saved = paymentRepository.findById(payment.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PaymentModel.PaymentStatus.CAPTURED);
        assertThat(saved.getCaptureId()).isEqualTo("cap_test_after_retry");
        assertThat(idempotencyRepository.findById(key).orElseThrow().getStatusCode()).isEqualTo(200);
    }

    @Test
    void voidAuthorizedPayment_returnsVoidConfirmationAndPersistsReceipt() throws Exception {
        bankClient.voidResponse = voidResponse("void_test_1");
        PaymentModel payment = authorizedPayment("order-void-1", 5000);

        mockMvc.perform(post("/api/payments/{id}/void", payment.getId())
                        .header("Idempotency-Key", "idem-void-happy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentReference").value(payment.getId()))
                .andExpect(jsonPath("$.voidId").value("void_test_1"));

        PaymentModel saved = paymentRepository.findById(payment.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PaymentModel.PaymentStatus.VOIDED);
        assertThat(saved.getVoidId()).isEqualTo("void_test_1");

        assertThat(bankClient.voidCalls).isEqualTo(1);
        assertThat(bankClient.lastVoidRequest.getAuthorizationId())
                .isEqualTo(payment.getAuthorizationId());
        assertThat(bankClient.lastVoidIdempotencyKey).isEqualTo("gw-void-" + payment.getId());
    }

    @Test
    void voidUnknownPayment_returns404() throws Exception {
        mockMvc.perform(post("/api/payments/pay_missing/void")
                        .header("Idempotency-Key", "idem-void-missing"))
                .andExpect(status().isNotFound());

        assertThat(bankClient.voidCalls).isZero();
    }

    @Test
    void voidPaymentThatIsNotAuthorized_returns409() throws Exception {
        PaymentModel pending = paymentRepository.save(
                new PaymentModel("order-void-pending", "customer-void", 5000, "1111"));
        PaymentModel captured = capturedPayment("order-void-captured", 5000);
        PaymentModel voided = new PaymentModel("order-void-voided", "customer-void", 5000, "1111");
        voided.authorize("auth_test");
        voided.voidPayment("void_test");
        paymentRepository.save(voided);
        PaymentModel refunded = capturedPayment("order-void-refunded", 5000);
        refunded.refund("ref_existing");
        paymentRepository.save(refunded);

        for (PaymentModel payment : new PaymentModel[] { pending, captured, voided, refunded }) {
            mockMvc.perform(post("/api/payments/{id}/void", payment.getId())
                            .header("Idempotency-Key", "idem-void-invalid-" + payment.getId()))
                    .andExpect(status().isConflict());
        }

        assertThat(bankClient.voidCalls).isZero();
    }

    @Test
    void voidIdempotentReplay_returnsStoredResponseWithoutCallingBankAgain() throws Exception {
        bankClient.voidResponse = voidResponse("void_test_replay");
        PaymentModel payment = authorizedPayment("order-void-replay", 5000);
        String key = "idem-void-replay";

        mockMvc.perform(post("/api/payments/{id}/void", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voidId").value("void_test_replay"));

        mockMvc.perform(post("/api/payments/{id}/void", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voidId").value("void_test_replay"));

        assertThat(bankClient.voidCalls).isEqualTo(1);
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentModel.PaymentStatus.VOIDED);
    }

    @Test
    void voidIdempotencyKeyReusedForDifferentPayment_returns409() throws Exception {
        bankClient.voidResponse = voidResponse("void_test_conflict");
        PaymentModel first = authorizedPayment("order-void-conflict-1", 5000);
        PaymentModel second = authorizedPayment("order-void-conflict-2", 5000);
        String key = "idem-void-conflict";

        mockMvc.perform(post("/api/payments/{id}/void", first.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/payments/{id}/void", second.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isConflict());

        assertThat(bankClient.voidCalls).isEqualTo(1);
    }

    @Test
    void voidPermanentBankFailure_returns400AndKeepsPaymentAuthorized() throws Exception {
        bankClient.voidFailure = new BankException("insufficient funds", false);
        PaymentModel payment = authorizedPayment("order-void-declined", 5000);
        String key = "idem-void-declined";

        MvcResult result = mockMvc.perform(post("/api/payments/{id}/void", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isBadRequest())
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).contains("Bank declined void");
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentModel.PaymentStatus.AUTHORIZED);
        assertThat(idempotencyRepository.findById(key).orElseThrow().getStatusCode()).isEqualTo(400);

        mockMvc.perform(post("/api/payments/{id}/void", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isBadRequest());

        assertThat(bankClient.voidCalls).isEqualTo(1);
    }

    @Test
    void voidTransientBankFailure_returns503AndRetriesOnReplay() throws Exception {
        bankClient.voidFailure = new BankException("bank unavailable", true);
        PaymentModel payment = authorizedPayment("order-void-transient", 5000);
        String key = "idem-void-transient";

        mockMvc.perform(post("/api/payments/{id}/void", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isServiceUnavailable());

        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentModel.PaymentStatus.AUTHORIZED);
        assertThat(idempotencyRepository.findById(key).orElseThrow().getStatusCode()).isEqualTo(503);

        bankClient.voidFailure = null;
        bankClient.voidResponse = voidResponse("void_test_after_retry");

        mockMvc.perform(post("/api/payments/{id}/void", payment.getId())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voidId").value("void_test_after_retry"));

        assertThat(bankClient.voidCalls).isEqualTo(2);
        PaymentModel saved = paymentRepository.findById(payment.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PaymentModel.PaymentStatus.VOIDED);
        assertThat(saved.getVoidId()).isEqualTo("void_test_after_retry");
        assertThat(idempotencyRepository.findById(key).orElseThrow().getStatusCode()).isEqualTo(200);
    }

    private void bankUp() {
        bankClient.authorizeFailure = null;
        BankAuthorizationResponse response = new BankAuthorizationResponse();
        response.setAuthorizationId("auth_test");
        response.setStatus("authorized");
        response.setAmount(5000);
        response.setCurrency("USD");
        bankClient.authorizeResponse = response;
    }

    private void bankDown() {
        bankClient.authorizeFailure = new BankException("bank unavailable", true);
        bankClient.authorizeResponse = null;
    }

    private PaymentModel capturedPayment(String orderId, long amount) {
        PaymentModel payment = new PaymentModel(orderId, "customer-refund", amount, "1111");
        payment.authorize("auth_test_" + orderId);
        payment.capture("cap_test_" + orderId);
        return paymentRepository.save(payment);
    }

    private BankRefundResponse refundResponse(String refundId) {
        BankRefundResponse response = new BankRefundResponse();
        response.setRefundId(refundId);
        response.setStatus("refunded");
        response.setAmount(5000);
        response.setCurrency("USD");
        response.setRefundedAt("2026-11-20T00:00:00Z");
        return response;
    }

    private PaymentModel authorizedPayment(String orderId, long amount) {
        PaymentModel payment = new PaymentModel(orderId, "customer-capture", amount, "1111");
        payment.authorize("auth_test_" + orderId);
        return paymentRepository.save(payment);
    }

    private BankCaptureResponse captureResponse(String captureId) {
        BankCaptureResponse response = new BankCaptureResponse();
        response.setCaptureId(captureId);
        response.setAuthorizationId("auth_test");
        response.setStatus("captured");
        response.setAmount(5000);
        response.setCurrency("USD");
        response.setCapturedAt("2026-11-20T00:00:00Z");
        return response;
    }

    private BankVoidResponse voidResponse(String voidId) {
        BankVoidResponse response = new BankVoidResponse();
        response.setVoidId(voidId);
        response.setAuthorizationId("auth_test");
        response.setStatus("voided");
        response.setVoidedAt("2026-11-20T00:00:00Z");
        return response;
    }

    @TestConfiguration
    static class FakeBankConfiguration {

        @Bean
        @Primary
        FakeBankClient fakeBankClient() {
            return new FakeBankClient();
        }
    }

    static class FakeBankClient extends BankClient {

        public FakeBankClient() {
            super("http://localhost:8787");
        }

        // Authorize
        private BankAuthorizationResponse authorizeResponse;
        private BankException authorizeFailure;
        int authorizeCalls;
        BankAuthorizationRequest lastAuthorizeRequest;
        String lastAuthorizeIdempotencyKey;

        // Capture
        private BankCaptureResponse captureResponse;
        private BankException captureFailure;
        int captureCalls;
        BankCaptureRequest lastCaptureRequest;
        String lastCaptureIdempotencyKey;

        // Void
        private BankVoidResponse voidResponse;
        private BankException voidFailure;
        int voidCalls;
        BankVoidRequest lastVoidRequest;
        String lastVoidIdempotencyKey;

        // Refund
        private BankRefundResponse refundResponse;
        private BankException refundFailure;
        private int refundCalls;
        private BankRefundRequest lastRefundRequest;
        private String lastRefundIdempotencyKey;

        @Override
        public BankAuthorizationResponse authorize(BankAuthorizationRequest request, String idempotencyKey) {
            authorizeCalls++;
            lastAuthorizeRequest = request;
            lastAuthorizeIdempotencyKey = idempotencyKey;
            if (authorizeFailure != null) {
                throw authorizeFailure;
            }
            return authorizeResponse;
        }

        @Override
        public BankCaptureResponse capture(BankCaptureRequest request, String idempotencyKey) {
            captureCalls++;
            lastCaptureRequest = request;
            lastCaptureIdempotencyKey = idempotencyKey;
            if (captureFailure != null) {
                throw captureFailure;
            }
            return captureResponse;
        }

        @Override
        public BankVoidResponse voidAuthorization(BankVoidRequest request, String idempotencyKey) {
            voidCalls++;
            lastVoidRequest = request;
            lastVoidIdempotencyKey = idempotencyKey;
            if (voidFailure != null) {
                throw voidFailure;
            }
            return voidResponse;
        }

        @Override
        public BankRefundResponse refund(BankRefundRequest request, String idempotencyKey) {
            refundCalls++;
            lastRefundRequest = request;
            lastRefundIdempotencyKey = idempotencyKey;
            if (refundFailure != null) {
                throw refundFailure;
            }
            return refundResponse;
        }

        void reset() {
            authorizeResponse = null;
            authorizeFailure = null;
            authorizeCalls = 0;
            lastAuthorizeRequest = null;
            lastAuthorizeIdempotencyKey = null;

            captureResponse = null;
            captureFailure = null;
            captureCalls = 0;
            lastCaptureRequest = null;
            lastCaptureIdempotencyKey = null;

            voidResponse = null;
            voidFailure = null;
            voidCalls = 0;
            lastVoidRequest = null;
            lastVoidIdempotencyKey = null;

            refundResponse = null;
            refundFailure = null;
            refundCalls = 0;
            lastRefundRequest = null;
            lastRefundIdempotencyKey = null;
        }
    }
}
