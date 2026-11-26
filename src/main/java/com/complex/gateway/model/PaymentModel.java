package com.complex.gateway.model;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.complex.gateway.statemachine.InvalidTransitionException;
import com.complex.gateway.statemachine.PaymentEvent;
import com.complex.gateway.statemachine.PaymentStateMachine;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import io.swagger.v3.oas.annotations.media.Schema;

    
    
    @Schema(description = "Payment receipt maintained by the gateway. Amounts are in USD")
    @Entity
    @Table(name = "payments", indexes = {
        @Index(name = "idx_payment_order", columnList = "orderId"),
        @Index(name = "idx_payment_customer", columnList = "customerId")
    })
    public class PaymentModel {
        private static final PaymentStateMachine STATE_MACHINE = new PaymentStateMachine();

        @Schema(description = "Current payment lifecycle state")
        public enum PaymentStatus {
            PENDING,
            AUTHORIZED,
            CAPTURED,
            REFUNDED,
            VOIDED,
            DECLINED;

            private static final Map<PaymentStatus, Map<PaymentEvent, PaymentStatus>> TRANSITIONS =
                    new EnumMap<>(PaymentStatus.class);

            static {
                TRANSITIONS.put(PENDING, Map.of(
                        PaymentEvent.AUTHORIZE, AUTHORIZED,
                        PaymentEvent.DECLINE, DECLINED));
                TRANSITIONS.put(AUTHORIZED, Map.of(
                        PaymentEvent.CAPTURE, CAPTURED,
                        PaymentEvent.VOID, VOIDED));
                TRANSITIONS.put(CAPTURED, Map.of(PaymentEvent.REFUND, REFUNDED));
                TRANSITIONS.put(REFUNDED, Map.of());
                TRANSITIONS.put(VOIDED, Map.of());
                TRANSITIONS.put(DECLINED, Map.of());
            }

            public PaymentStatus targetFor(PaymentEvent event) {
                return TRANSITIONS.get(this).get(event);
            }

            public Set<PaymentEvent> allowedEvents() {
                return Collections.unmodifiableSet(TRANSITIONS.get(this).keySet());
            }
        }
        public static final String DEFAULT_CURRENCY = "USD";
        public static final String DEFAULT_CARD_BRAND = "VISA";
        @Id
        @Column(length = 40)
        private String id;

        @Column(nullable = false, unique = true)
        private String orderId;

        @Column(nullable = false, length = 3)
        private String currency;

        @Column(nullable = false)
        private String customerId;

        @Schema(description = "Amount in US cents", example = "5000")
        @Column(nullable = false)
        private long amount;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false, length = 20)
        private PaymentStatus status;

        @Schema(description = "Last four digits of the card number; the full card number is not stored")
        @Column(nullable = false, length = 4)
        private String cardLast4;

        @Column(length = 20)
        private String cardBrand;

        @Column(name = "authorization_id")
        private String authorizationId;

        @Column(name = "capture_id")
        private String captureId;

        @Column(name = "void_id")
        private String voidId;

        @Column(name = "refund_id")
        private String refundId;

        @Column(name = "refunded_at")
        private Instant refundedAt;

        @Column(name = "authorized_at")
        private Instant authorizedAt;

        @Column(name = "captured_at")
        private Instant capturedAt;

        @Column(name = "voided_at")
        private Instant voidedAt;

        @Column(name = "bank_call_pending")
        private boolean bankCallPending = false;

        @Column(name = "bank_call_operation", length = 20)
        private String bankCallOperation;

        @Version
        private Long version;

        @Column(nullable = false, updatable = false)
        private Instant createdAt;

        @Column(nullable = false)
        private Instant updatedAt;

        protected PaymentModel() {
        }

        public PaymentModel(String orderId, String customerId, long amount, String cardLast4) {
            this(orderId, customerId, amount, DEFAULT_CURRENCY, cardLast4, DEFAULT_CARD_BRAND);
        }

        public PaymentModel(String orderId, String customerId, long amount, String cardLast4, String cardBrand, String currency) {
            this.id = "pay_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            this.orderId = orderId;
            this.customerId = customerId;
            this.amount = amount;
            this.currency = DEFAULT_CURRENCY;
            this.cardLast4 = cardLast4;
            this.cardBrand = DEFAULT_CARD_BRAND;
            this.status = PaymentStatus.PENDING;
        }

        public String toString() {
             Instant now = Instant.now();
            DateTimeFormatter utcFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(ZoneOffset.UTC);
        System.out.println("UTC Date & Time:   " + utcFormatter.format(now));
            return """
                        {
            "id": "%s", 
            "orderId": "%s",
            "customerId": "%s",
            "amount": %d,
            "currency": "%s",
            "cardLast4": "%s",
            "cardBrand": "%s",
            "status": "%s",                
            "createdAt": "%s"
            }
                    """.formatted(id, orderId, customerId, amount, currency, cardLast4, cardBrand, status, utcFormatter.format(now));
        }

        @PrePersist
        void onCreate() {
            createdAt = updatedAt = Instant.now();
        }

        @PreUpdate
        void onUpdate() {
            updatedAt = Instant.now();
        }

        public String getId() {
            return id;
        }

        public String getOrderId() {
            return orderId;
        }

        public String getCustomerId() {
            return customerId;
        }

        public long getAmount() {
            return amount;
        }

        public String getCurrency() {
            return currency;
        }

        public PaymentStatus getStatus() {
            return status;
        }

        public String getCardLast4() {
            return cardLast4;
        }

        public String getCardBrand() {
            return cardBrand;
        }

        public Instant getCreatedAt() {
            return createdAt;
        }

        public Instant getUpdatedAt() {
            return updatedAt;
        }
        

        public void authorize(String authorizationId) {
            PaymentStatus nextStatus = nextStatus(PaymentEvent.AUTHORIZE);
            this.authorizationId = authorizationId;
            this.authorizedAt = Instant.now();
            this.status = nextStatus;
        }

        public void decline() {
            PaymentStatus nextStatus = nextStatus(PaymentEvent.DECLINE);
            this.status = nextStatus;
        }

        public void capture(String captureId) {
            PaymentStatus nextStatus = nextStatus(PaymentEvent.CAPTURE);
            this.captureId = captureId;
            this.capturedAt = Instant.now();
            this.status = nextStatus;
        }

        public void voidPayment(String voidId) {
            PaymentStatus nextStatus = nextStatus(PaymentEvent.VOID);
            this.voidId = voidId;
            this.voidedAt = Instant.now();
            this.status = nextStatus;
        }

        public void refund(String refundId) {
            PaymentStatus nextStatus = nextStatus(PaymentEvent.REFUND);
            this.refundId = refundId;
            this.refundedAt = Instant.now();
            this.status = nextStatus;
        }

        private PaymentStatus nextStatus(PaymentEvent event) {
            try {
                PaymentStatus next = STATE_MACHINE.next(this.status, event);
                return next;
            } catch (InvalidTransitionException e) {
                String action = event.name().toLowerCase(Locale.ROOT);
                throw new InvalidTransitionException(this.status, event, e.getAllowedEvents(),
                        "Cannot " + action + " payment " + id + " with status " + status);
            }
        }

        public String getAuthorizationId() {
            return authorizationId;
        }

        public String getCaptureId() {
            return captureId;
        }

        public String getVoidId() {
            return voidId;
        }

        public String getRefundId() {
            return refundId;
        }

        public Instant getRefundedAt() {
            return refundedAt;
        }

        public void setAuthorizationId(String authorizationId) {
            this.authorizationId = authorizationId;
        }

        public void setAuthorizedAt(Instant authorizedAt) {
            this.authorizedAt = authorizedAt;
        }

        public void setCaptureId(String captureId) {
            this.captureId = captureId;
        }

        public void setCapturedAt(Instant capturedAt) {
            this.capturedAt = capturedAt;
        }

        public void setVoidId(String voidId) {
            this.voidId = voidId;
        }

        public void setVoidedAt(Instant voidedAt) {
            this.voidedAt = voidedAt;
        }

        public void setRefundId(String refundId) {
            this.refundId = refundId;
        }
        public void setRefundedAt(Instant refundedAt) {
            this.refundedAt = refundedAt;
        }

        public boolean getBankCallPending() {
            return bankCallPending;
        }

        public void setBankCallPending(boolean bankCallPending) {
            this.bankCallPending = bankCallPending;
        }

        public String getBankCallOperation() {
            return bankCallOperation;
        }

        public void setBankCallOperation(String bankCallOperation) {
            this.bankCallOperation = bankCallOperation;
        }

    }
