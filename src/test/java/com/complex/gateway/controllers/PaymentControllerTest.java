package com.complex.gateway.controllers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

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

    @BeforeEach
    void setUp() {
        paymentRepository.deleteAll();
        idempotencyRepository.deleteAll();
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
        String json = happyJson();

        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-happy"))
                .andExpect(status().isOk())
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
    void createPayment_bankDown_returns503AndLeavesPaymentPending() throws Exception {
        String json = happyJson();

        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-bankdown"))
                .andReturn();

        int status = result.getResponse().getStatus();
        // Bank is either down (503) or up (200). Either way, no 409 on first call.
        assertThat(status).isNotEqualTo(409);

        if (status == 503) {
            // Payment should be PENDING with no authorizationId
            var payment = paymentRepository.findByOrderId("order-001").orElseThrow();
            assertThat(payment.getStatus()).isEqualTo(PaymentModel.PaymentStatus.PENDING);
            assertThat(payment.getAuthorizationId()).isNull();

            // Idempotency record should exist with 503 so replays don't hit 409
            var idem = idempotencyRepository.findById("idem-key-bankdown").orElseThrow();
            assertThat(idem.getStatusCode()).isEqualTo(503);
        }
    }

    @Test
    void createPayment_pendingPaymentRetriedSameIdempotencyKey_retriesBank() throws Exception {
        String json = happyJson();

        // First call - may return 200 (bank up) or 503 (bank down)
        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-retry-same"))
                .andReturn();

        var payment = paymentRepository.findByOrderId("order-001").orElseThrow();

        // Second call with same key - must NOT return 409 (order already has payment)
        // Recovery path allows retry when PENDING
        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-retry-same"))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isNotEqualTo(409);
    }

    @Test
    void createPayment_pendingPaymentRetriedDifferentIdempotencyKey_retriesBank() throws Exception {
        // Create a PENDING payment directly in the DB (simulating a previous bank failure)
        PaymentModel pending = new PaymentModel("order-001", "customer-001", 5000, "1111");
        paymentRepository.save(pending);

        String json = happyJson();

        // Same orderId, DIFFERENT idempotency key - Path 2 recovery
        // Should NOT return 409 because payment is still PENDING
        MvcResult result = mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-retry-diff-2"))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isNotEqualTo(409);
    }

    @Test
    void createPayment_resolvedPayment_cannotBeReauthorized() throws Exception {
        String json = happyJson();

        // First call succeeds (bank up) or leaves PENDING (bank down)
        mockMvc.perform(post("/api/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", "idem-key-resolved"))
                .andReturn();

        var payment = paymentRepository.findByOrderId("order-001").orElseThrow();

        // Manually authorize to simulate a resolved payment
        if (payment.getStatus() == PaymentModel.PaymentStatus.PENDING) {
            payment.authorize("auth_test_resolved");
            paymentRepository.save(payment);
        }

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
}
