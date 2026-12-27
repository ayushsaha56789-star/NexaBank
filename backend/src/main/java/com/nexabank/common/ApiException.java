package com.nexabank.common;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpStatus;

/**
 * A failure the client may see: an HTTP status, a stable machine-readable {@code code} and a
 * message that is safe to show the customer as-is. Never put internal details in the message.
 *
 * <p>{@code extra} adds top-level fields to the error body (e.g. {@code attemptsLeft}); it must
 * only hold values that are safe to disclose.
 */
public class ApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final HttpStatus status;
    private final String code;
    private final transient Map<String, Object> extra;
    private final transient Map<String, String> fields;

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, Map.of(), Map.of());
    }

    public ApiException(HttpStatus status, String code, String message, Map<String, Object> extra,
            Map<String, String> fields) {
        super(message, null, false, false);
        this.status = status;
        this.code = code;
        this.extra = Collections.unmodifiableMap(new LinkedHashMap<>(extra));
        this.fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, Object> extra() {
        return extra;
    }

    public Map<String, String> fields() {
        return fields;
    }

    /** A copy with an extra top-level field in the error body. */
    public ApiException with(String key, Object value) {
        Map<String, Object> e = new LinkedHashMap<>(extra);
        e.put(key, value);
        return new ApiException(status, code, getMessage(), e, fields);
    }

    // ---- factories --------------------------------------------------------------------------

    public static ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static ApiException invalidField(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message, Map.of(), Map.of(field, message));
    }

    public static ApiException unauthorized(String code, String message) {
        return new ApiException(HttpStatus.UNAUTHORIZED, code, message);
    }

    public static ApiException forbidden(String code, String message) {
        return new ApiException(HttpStatus.FORBIDDEN, code, message);
    }

    /** 404 for a missing row, and equally for a row owned by someone else. */
    public static ApiException notFound(String what) {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", what + " not found.");
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    /** 422: the request is well-formed but breaks a business rule (funds, limits, ...). */
    public static ApiException rule(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }

    public static ApiException locked(String code, String message, long retryAfterSeconds) {
        return new ApiException(HttpStatus.LOCKED, code, message)
                .with("retryAfter", Math.max(1, retryAfterSeconds));
    }

    public static ApiException tooManyRequests(long retryAfterSeconds) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                "Too many requests. Please wait a moment and try again.")
                .with("retryAfter", Math.max(1, retryAfterSeconds));
    }
}
