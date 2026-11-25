package com.complex.gateway.repository;

import java.util.List;
import java.util.Optional;

import com.complex.gateway.model.PaymentModel;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface PaymentRepository extends JpaRepository<PaymentModel, String> {
    Optional<PaymentModel> findByOrderId(String orderId);

    Page<PaymentModel> findByCustomerId(String customerId, Pageable pageable);

    boolean existsByOrderId(String orderId);
    //Used to get pending orders and retry in background
    List<PaymentModel> findByStatus(PaymentModel.PaymentStatus status);

    List<PaymentModel> findByBankCallPending(boolean bankCallPending);

    @Transactional
    @Modifying
    @Query("UPDATE PaymentModel p SET p.bankCallPending = :pending, p.bankCallOperation = :operation WHERE p.id = :id")
    void updateBankCallFlags(@Param("id") String id, @Param("pending") boolean pending, @Param("operation") String operation);
}
