package com.complex.gateway.model;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

import com.complex.gateway.statemachine.InvalidTransitionException;
import com.complex.gateway.statemachine.PaymentEvent;
import com.complex.gateway.statemachine.PaymentState;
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

    
    
    @Entity
    @Table(name = "payments", indexes = {
        @Index(name = "idx_payment_order", columnList = "orderId"),
        @Index(name = "idx_payment_customer", columnList = "customerId")
    })
    public class PaymentModel {
        private static final PaymentStateMachine STATE_MACHINE = new PaymentStateMachine();

        public enum PaymentStatus {
            PENDING, AUTHORIZED, CAPTURED, REFUNDED, VOIDED, DECLINED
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

        @Column(nullable = false)
        private long amount;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false, length = 20)
        private PaymentStatus status;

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
            this.status = nextStatus;
        }

        public void decline() {
            if (this.status != PaymentStatus.PENDING) {
                throw new IllegalStateException(
                        "Cannot decline payment " + id + " with status " + this.status
                );
            }
            this.status = PaymentStatus.DECLINED;
        }

        /**
         * Capture this payment. Can only be called when status is AUTHORIZED.
         * Sets captureId and transitions to CAPTURED atomically.
         */
        public void capture(String captureId) {
            PaymentStatus nextStatus = nextStatus(PaymentEvent.CAPTURE);
            this.captureId = captureId;
            this.status = nextStatus;
        }

        /**
         * Void this payment. Can only be called when status is AUTHORIZED.
         * Sets voidId and transitions to VOIDED atomically.
         */
        public void voidPayment(String voidId) {
            PaymentStatus nextStatus = nextStatus(PaymentEvent.VOID);
            this.voidId = voidId;
            this.status = nextStatus;
        }

        public void refund(String refundId) {
            PaymentStatus nextStatus = nextStatus(PaymentEvent.REFUND);
            this.refundId = refundId;
            this.refundedAt = Instant.now();
            this.status = nextStatus;
        }

        private PaymentStatus nextStatus(PaymentEvent event) {
            PaymentState current = PaymentState.valueOf(status.name());
            try {
                PaymentState next = STATE_MACHINE.next(current, event);
                return PaymentStatus.valueOf(next.name());
            } catch (InvalidTransitionException e) {
                String action = event.name().toLowerCase(Locale.ROOT);
                throw new InvalidTransitionException(current, event, e.getAllowedEvents(),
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

    }
