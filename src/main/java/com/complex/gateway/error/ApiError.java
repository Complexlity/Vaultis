package com.complex.gateway.error;

import java.time.LocalDateTime;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Structured error returned for request parsing and validation failures")
public class ApiError {

    @Schema(example = "2026-11-26T11:55:41")
    private LocalDateTime timestamp;
    @Schema(example = "400")
    private int status;
    @Schema(example = "Bad Request")
    private String error;
    @Schema(example = "Validation failed")
    private String message;
    @Schema(example = "/api/payments")
    private String path;
    @Schema(description = "Optional field-level validation or parsing details")
    private Object details; // new field: validation errors or parse-error info

    public ApiError(int status, String error, String message, String path) {
        this.timestamp = LocalDateTime.now();
        this.status = status;
        this.error = error;
        this.message = message;
        this.path = path;
    }

    public ApiError(int status, String error, String message, String path, Object details) {
        this(status, error, message, path);
        this.details = details;
    }

    public LocalDateTime getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(LocalDateTime timestamp) {
        this.timestamp = timestamp;
    }

    public int getStatus() {
        return status;
    }

    public void setStatus(int status) {
        this.status = status;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public Object getDetails() {
        return details;
    }

    public void setDetails(Object details) {
        this.details = details;
    }

    public static ApiError badRequest(String message, String path) {
        return new ApiError(400, "Bad Request", message, path);
    }

    public static ApiError badRequest(String message, String path, Object details) {
        return new ApiError(400, "Bad Request", message, path, details);
    }

    public static ApiError internalServerError(String message, String path) {
        return new ApiError(500, "Internal Server Error", message, path);
    }
}
