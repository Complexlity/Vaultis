package com.complex.gateway.error;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.http.converter.HttpMessageNotReadableException;

import jakarta.servlet.http.HttpServletRequest;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Pattern FIELD_PATTERN = Pattern.compile("\\[\"([^\"]+)\"\\]");

    // JSON parse errors (e.g. amount = "wow" instead of a number)
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex, HttpServletRequest request) {

        String raw = ex.getMessage() != null ? ex.getMessage() : "Invalid request body";
        String field = extractFieldName(ex);
        String message = (field != null)
                ? "Invalid value for field '" + field + "': " + cleanMessage(raw)
                : "Invalid request body: " + cleanMessage(raw);

        Map<String, String> details = new HashMap<>();
        if (field != null) {
            details.put(field, cleanMessage(raw));
        }

        ApiError error;
        if (!details.isEmpty()) {
            error = ApiError.badRequest(message, request.getRequestURI(), details);
        } else {
            error = ApiError.badRequest(message, request.getRequestURI());
        }
        return new ResponseEntity<>(error, HttpStatus.BAD_REQUEST);
    }

    // Validation errors (@Valid on @RequestBody)
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidationExceptions(
            MethodArgumentNotValidException ex, HttpServletRequest request) {

        Map<String, String> errors = new HashMap<>();
        ex.getBindingResult().getAllErrors().forEach((error) -> {
            String fieldName = ((FieldError) error).getField();
            String errorMessage = error.getDefaultMessage();
            errors.put(fieldName, errorMessage);
        });

        ApiError error = ApiError.badRequest("Validation failed", request.getRequestURI(), errors);
        return new ResponseEntity<>(error, HttpStatus.BAD_REQUEST);
    }

    // Generic fallback for any other exceptions
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleGeneric(Exception ex, HttpServletRequest request) {
        ApiError error = ApiError.internalServerError(ex.getMessage(), request.getRequestURI());
        return new ResponseEntity<>(error, HttpStatus.INTERNAL_SERVER_ERROR);
    }

    // Pull the field name out of Jackson messages like:
    // ...through reference chain: com.complex.gateway.controllers.CardPaymentRequest["amount"]
    // Searches the exception and its cause chain since the field lives in the nested cause.
    private String extractFieldName(Throwable ex) {
        Throwable t = ex;
        while (t != null) {
            String message = t.getMessage();
            if (message != null) {
                Matcher m = FIELD_PATTERN.matcher(message);
                String last = null;
                while (m.find()) {
                    last = m.group(1);
                }
                if (last != null) {
                    return last;
                }
            }
            t = t.getCause();
        }
        return null;
    }

    // Trim the Jackson message to something readable (drop the noisy prefix)
    private String cleanMessage(String message) {
        if (message == null) {
            return "Invalid value";
        }
        int idx = message.indexOf("Cannot deserialize");
        if (idx >= 0) {
            return message.substring(idx).trim();
        }
        return message.trim();
    }
}
