package com.complex.gateway.repository;

import com.complex.gateway.model.IdempotencyModel;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IdempotencyRepository extends JpaRepository<IdempotencyModel, String> {
}
