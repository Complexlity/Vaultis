package com.complex.gateway.repository;

import java.util.Optional;

import com.complex.gateway.model.PaymentModel;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentRepository extends JpaRepository<PaymentModel, String> {
    Optional<PaymentModel> findByOrderId(String orderId);
    boolean existsByOrderId(String orderId);
}
