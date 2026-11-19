package com.complex.gateway.bank;

import com.fasterxml.jackson.annotation.JsonProperty;

public class BankVoidRequest {

    @JsonProperty("authorization_id")
    private String authorizationId;

    public BankVoidRequest(String authorizationId) {
        this.authorizationId = authorizationId;
    }

    public String getAuthorizationId() {
        return authorizationId;
    }

    public void setAuthorizationId(String authorizationId) {
        this.authorizationId = authorizationId;
    }
}
