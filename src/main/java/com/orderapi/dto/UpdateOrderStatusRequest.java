package com.orderapi.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public class UpdateOrderStatusRequest {

    @JsonProperty("status")
    private String status;

    public UpdateOrderStatusRequest() {
    }

    public UpdateOrderStatusRequest(String status) {
        this.status = status;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }
}
