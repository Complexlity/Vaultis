package com.complex.gateway.repository;

import java.util.List;
import java.util.Optional;

import com.complex.gateway.model.PaymentModel;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentRepository extends JpaRepository<PaymentModel, String> {
    Optional<PaymentModel> findByOrderId(String orderId);

    Page<PaymentModel> findByCustomerId(String customerId, Pageable pageable);

    boolean existsByOrderId(String orderId);
    //Used to get pending orders and retry in background
    List<PaymentModel> findByStatus(PaymentModel.PaymentStatus status);
}
