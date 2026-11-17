package com.complex.gateway.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.complex.gateway.model.IdempotencyModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Optional;

@SpringBootTest
class IdempotencyRepositoryTest {

    @Autowired
    private IdempotencyRepository idempotencyRepository;

    @BeforeEach
    void setUp() {
        idempotencyRepository.deleteAll();
    }

    @Test
    void saveAndFindById_persistsIdempotencyRecord() {
        IdempotencyModel idem = new IdempotencyModel("key-1", "hash-1", "pay-1");
        idem.setResponseBody("response body");
        idem.setStatusCode(200);

        IdempotencyModel saved = idempotencyRepository.save(idem);

        assertThat(saved.getKey()).isEqualTo("key-1");
        assertThat(saved.getRequestHash()).isEqualTo("hash-1");
        assertThat(saved.getPaymentId()).isEqualTo("pay-1");
        assertThat(saved.getResponseBody()).isEqualTo("response body");
        assertThat(saved.getStatusCode()).isEqualTo(200);

        Optional<IdempotencyModel> found = idempotencyRepository.findById("key-1");
        assertThat(found).isPresent();
        assertThat(found.get().getKey()).isEqualTo("key-1");
        assertThat(found.get().getResponseBody()).isEqualTo("response body");
        assertThat(found.get().getStatusCode()).isEqualTo(200);
    }

    @Test
    void findById_returnsEmptyWhenKeyDoesNotExist() {
        Optional<IdempotencyModel> found = idempotencyRepository.findById("non-existent-key");
        assertThat(found).isEmpty();
    }
}
