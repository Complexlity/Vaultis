package com.complex.gateway.bank;

import com.fasterxml.jackson.annotation.JsonProperty;

public class BankVoidResponse {

    @JsonProperty("void_id")
    private String voidId;

    @JsonProperty("authorization_id")
    private String authorizationId;

    private String status;

    @JsonProperty("voided_at")
    private String voidedAt;

    public String getVoidId() {
        return voidId;
    }

    public void setVoidId(String voidId) {
        this.voidId = voidId;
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

    public String getVoidedAt() {
        return voidedAt;
    }

    public void setVoidedAt(String voidedAt) {
        this.voidedAt = voidedAt;
    }
}
