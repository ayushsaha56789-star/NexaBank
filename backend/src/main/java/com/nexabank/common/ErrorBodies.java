package com.nexabank.common;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import tools.jackson.databind.json.JsonMapper;

/**
 * The one error shape: {@code {message, code, fields?, requestId?, ...extra}}. Used by the MVC
 * exception handler and by the security filters, which run before MVC.
 */
public final class ErrorBodies {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ErrorBodies() {
    }

    public static Map<String, Object> body(String code, String message, Map<String, String> fields,
            Map<String, Object> extra, String requestId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("code", code);
        if (fields != null && !fields.isEmpty()) {
            body.put("fields", fields);
        }
        if (extra != null) {
            extra.forEach(body::putIfAbsent);
        }
        if (requestId != null) {
            body.put("requestId", requestId);
        }
        return body;
    }

    public static ResponseEntity<Map<String, Object>> entity(ApiException e, String requestId) {
        ResponseEntity.BodyBuilder b = ResponseEntity.status(e.status()).contentType(MediaType.APPLICATION_JSON);
        Object retry = e.extra().get("retryAfter");
        if (retry != null && (e.status() == HttpStatus.TOO_MANY_REQUESTS || e.status() == HttpStatus.LOCKED)) {
            b.header(HttpHeaders.RETRY_AFTER, retry.toString());
        }
        return b.body(body(e.code(), e.getMessage(), e.fields(), e.extra(), requestId));
    }

    /** Writes an error straight to the servlet response (for filters and security handlers). */
    public static void write(HttpServletRequest request, HttpServletResponse response, ApiException e)
            throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(e.status().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        Object retry = e.extra().get("retryAfter");
        if (retry != null) {
            response.setHeader(HttpHeaders.RETRY_AFTER, retry.toString());
        }
        Object rid = request.getAttribute(ClientInfo.REQUEST_ID_ATTRIBUTE);
        JSON.writeValue(response.getOutputStream(),
                body(e.code(), e.getMessage(), e.fields(), e.extra(), rid == null ? null : rid.toString()));
    }
}
