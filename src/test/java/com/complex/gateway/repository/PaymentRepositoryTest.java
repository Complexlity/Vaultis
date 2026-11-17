package com.complex.gateway.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.complex.gateway.model.PaymentModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;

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
}
