package com.complex.gateway.bank;

import com.fasterxml.jackson.annotation.JsonProperty;

public class BankCaptureRequest {

    @JsonProperty("authorization_id")
    private String authorizationId;

    @JsonProperty("amount")
    private long amount;


    public BankCaptureRequest(String authorizationId, long amount) {
        this.authorizationId = authorizationId;
        this.amount = amount;
    }

    public String getAuthorizationId() {
        return authorizationId;
    }

    public void setAuthorizationId(String authorizationId) {
        this.authorizationId = authorizationId;
    }

    public long getAmount() {
        return amount;
    }

    public void setAmount(long amount) {
        this.amount = amount;
    }
}
