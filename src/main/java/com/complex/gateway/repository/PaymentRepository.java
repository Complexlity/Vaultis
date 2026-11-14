package com.complex.gateway.repository;

import java.util.List;

import com.complex.gateway.model.PaymentModel.Payment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentRepository extends JpaRepository<Payment, String> {
    List<Payment> findByOrderId(String orderId);
}
