package com.complex.gateway.bank;

import com.fasterxml.jackson.annotation.JsonProperty;

public class BankRefundRequest {

    @JsonProperty("capture_id")
    private String captureId;

    private long amount;

    public BankRefundRequest(String captureId, long amount) {
        this.captureId = captureId;
        this.amount = amount;
    }

    public String getCaptureId() {
        return captureId;
    }

    public void setCaptureId(String captureId) {
        this.captureId = captureId;
    }

    public long getAmount() {
        return amount;
    }

    public void setAmount(long amount) {
        this.amount = amount;
    }
}
