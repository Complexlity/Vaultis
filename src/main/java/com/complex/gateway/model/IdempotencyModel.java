package com.complex.gateway.model;

import java.time.Instant;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

@Entity
@Table(name = "idempotency_keys")
public class IdempotencyModel {
    @Id
    @Column(length = 128)
    private String key;

    @Column(nullable = false)
    private String requestHash;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private String paymentId;

    @Column(length = 4096)
    private String responseBody;

    @Column
    private Integer statusCode;

    protected IdempotencyModel() {
    }

    public IdempotencyModel(String key, String requestHash, String paymentId) {
        this.key = key;
        this.requestHash = requestHash;
        this.paymentId = paymentId;
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public void setRequestHash(String requestHash) {
        this.requestHash = requestHash;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public String getPaymentId() {
        return paymentId;
    }

    public void setPaymentId(String paymentId) {
        this.paymentId = paymentId;
    }

    public String getResponseBody() {
        return responseBody;
    }

    public void setResponseBody(String responseBody) {
        this.responseBody = responseBody;
    }

    public Integer getStatusCode() {
        return statusCode;
    }

    public void setStatusCode(Integer statusCode) {
        this.statusCode = statusCode;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof IdempotencyModel that))
            return false;
        return Objects.equals(key, that.key);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(key);
    }

    @Override
    public String toString() {
        return "IdempotencyModel{" + "key='" + key + '\'' + ", requestHash='" + requestHash + '\''
                + ", createdAt=" + createdAt + ", paymentId='" + paymentId + '\'' + ", statusCode=" + statusCode + '}';
    }
}
