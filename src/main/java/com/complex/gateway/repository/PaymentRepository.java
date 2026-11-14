package com.complex.gateway.repository;

import java.util.List;

import com.complex.gateway.model.PaymentModel;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentRepository extends JpaRepository<PaymentModel, String> {
    List<PaymentModel> findByOrderId(String orderId);
}
