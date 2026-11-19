package com.complex.gateway.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.complex.gateway.model.PaymentModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;

import java.util.List;
import java.util.Optional;

@SpringBootTest
class PaymentRepositoryTest {

    @Autowired
    private PaymentRepository paymentRepository;

    @BeforeEach
    void setUp() {
        paymentRepository.deleteAll();
    }

    @Test
    void saveAndFindById_persistsPayment() {
        PaymentModel payment = new PaymentModel("order-1", "customer-1", 5000, "1111");
        PaymentModel saved = paymentRepository.save(payment);

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getOrderId()).isEqualTo("order-1");
        assertThat(saved.getCustomerId()).isEqualTo("customer-1");
        assertThat(saved.getAmount()).isEqualTo(5000L);

        Object status = saved.getStatus();
        assertThat(status.toString()).isEqualTo("PENDING");

        PaymentModel found = paymentRepository.findById(saved.getId()).orElse(null);
        assertThat(found).isNotNull();
        assertThat(found.getOrderId()).isEqualTo("order-1");
    }

    @Test
    void findByOrderId_returnsSinglePaymentForOrder() {
        PaymentModel p1 = new PaymentModel("order-shared", "customer-1", 5000, "1111");
        PaymentModel p3 = new PaymentModel("order-other", "customer-3", 1000, "3333");

        paymentRepository.save(p1);
        paymentRepository.save(p3);

        Optional<PaymentModel> result = paymentRepository.findByOrderId("order-shared");

        assertThat(result).isPresent();
        assertThat(result.get().getOrderId()).isEqualTo("order-shared");
        assertThat(result.get().getCustomerId()).isEqualTo("customer-1");
    }

    @Test
    void findByStatus_returnsPaymentsWithStatus() {
        PaymentModel p1 = new PaymentModel("order-1", "customer-1", 5000, "1111");
        PaymentModel p2 = new PaymentModel("order-2", "customer-2", 3000, "2222");
        PaymentModel p3 = new PaymentModel("order-3", "customer-3", 1000, "3333");

        p2.authorize("auth_123");

        paymentRepository.save(p1);
        paymentRepository.save(p2);
        paymentRepository.save(p3);

        List<PaymentModel> pending = paymentRepository.findByStatus(PaymentModel.PaymentStatus.PENDING);
        List<PaymentModel> authorized = paymentRepository.findByStatus(PaymentModel.PaymentStatus.AUTHORIZED);

        assertThat(pending).hasSize(2);
        assertThat(pending).extracting(PaymentModel::getOrderId)
                .containsExactlyInAnyOrder("order-1", "order-3");
        assertThat(authorized).hasSize(1);
        assertThat(authorized.get(0).getOrderId()).isEqualTo("order-2");
    }

    @Test
    void save_duplicateOrderId_throwsConstraintViolation() {
        PaymentModel p1 = new PaymentModel("order-dup", "customer-1", 5000, "1111");
        PaymentModel p2 = new PaymentModel("order-dup", "customer-2", 3000, "2222");

        paymentRepository.save(p1);

        assertThatThrownBy(() -> paymentRepository.save(p2))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void newPayment_defaultsToPendingStatus() {
        PaymentModel payment = new PaymentModel("order-1", "customer-1", 1000, "1111");

        Object status = payment.getStatus();
        assertThat(status.toString()).isEqualTo("PENDING");
        assertThat(payment.getCurrency()).isEqualTo(PaymentModel.DEFAULT_CURRENCY);
        assertThat(payment.getCardBrand()).isEqualTo(PaymentModel.DEFAULT_CARD_BRAND);
    }

    @Test
    void authorize_transitionsPendingToAuthorizedAtomic() {
        PaymentModel payment = new PaymentModel("order-auth", "customer-1", 5000, "1111");
        paymentRepository.save(payment);

        payment.authorize("auth_550e8400");
        paymentRepository.save(payment);

        assertThat(payment.getAuthorizationId()).isEqualTo("auth_550e8400");
        assertThat(payment.getStatus()).isEqualTo(PaymentModel.PaymentStatus.AUTHORIZED);

        // Persisted atomically
        PaymentModel found = paymentRepository.findById(payment.getId()).orElseThrow();
        assertThat(found.getAuthorizationId()).isEqualTo("auth_550e8400");
        assertThat(found.getStatus()).isEqualTo(PaymentModel.PaymentStatus.AUTHORIZED);
    }

    @Test
    void authorize_onNonPendingThrowsException() {
        PaymentModel payment = new PaymentModel("order-auth2", "customer-1", 5000, "1111");
        payment.authorize("auth_first");

        assertThatThrownBy(() -> payment.authorize("auth_second"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Cannot authorize");
    }

    @Test
    void decline_transitionsPendingToDeclined() {
        PaymentModel payment = new PaymentModel("order-decline", "customer-1", 5000, "1111");
        paymentRepository.save(payment);

        payment.decline();
        paymentRepository.save(payment);

        assertThat(payment.getStatus()).isEqualTo(PaymentModel.PaymentStatus.DECLINED);
        assertThat(payment.getAuthorizationId()).isNull();

        PaymentModel found = paymentRepository.findById(payment.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(PaymentModel.PaymentStatus.DECLINED);
    }

    @Test
    void decline_onNonPendingThrowsException() {
        PaymentModel payment = new PaymentModel("order-decline2", "customer-1", 5000, "1111");
        payment.authorize("auth_x");

        assertThatThrownBy(() -> payment.decline())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Cannot decline");
    }
}
