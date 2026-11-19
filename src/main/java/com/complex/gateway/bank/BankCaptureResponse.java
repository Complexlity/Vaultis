package com.complex.gateway.bank;

import com.fasterxml.jackson.annotation.JsonProperty;

public class BankCaptureResponse {

    @JsonProperty("capture_id")
    private String captureId;

    @JsonProperty("authorization_id")
    private String authorizationId;

    private String status;

    private long amount;

    private String currency;

    @JsonProperty("captured_at")
    private String capturedAt;

    public BankCaptureResponse() {
    }

    public String getCaptureId() {
        return captureId;
    }

    public void setCaptureId(String captureId) {
        this.captureId = captureId;
    }

    public String getAuthorizationId() {
        return authorizationId;
    }

    public void setAuthorizationId(String authorizationId) {
        this.authorizationId = authorizationId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public long getAmount() {
        return amount;
    }

    public void setAmount(long amount) {
        this.amount = amount;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public String getCapturedAt() {
        return capturedAt;
    }

    public void setCapturedAt(String capturedAt) {
        this.capturedAt = capturedAt;
    }
}
