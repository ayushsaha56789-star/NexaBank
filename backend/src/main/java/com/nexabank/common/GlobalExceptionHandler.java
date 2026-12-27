package com.nexabank.common;

import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestCookieException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Maps every exception to the uniform error body. Unknown failures become a 500 with a request
 * id and nothing else: no exception text, class names, SQL or stack traces reach the client.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Map<String, Object>> api(ApiException e, HttpServletRequest req) {
        if (e.status().is5xxServerError()) {
            log.error("API error {} {}", e.code(), e.getMessage());
        }
        return ErrorBodies.entity(e, requestId(req));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, Object>> invalid(MethodArgumentNotValidException e, HttpServletRequest req) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (FieldError fe : e.getBindingResult().getFieldErrors()) {
            fields.putIfAbsent(fe.getField(), fe.getDefaultMessage() == null ? "Invalid value." : fe.getDefaultMessage());
        }
        e.getBindingResult().getGlobalErrors()
                .forEach(ge -> fields.putIfAbsent(ge.getObjectName(), ge.getDefaultMessage()));
        String message = fields.isEmpty() ? "Check the highlighted fields." : fields.values().iterator().next();
        return ErrorBodies.entity(new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message, Map.of(), fields),
                requestId(req));
    }

    @ExceptionHandler({HandlerMethodValidationException.class, ConstraintViolationException.class,
            MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    ResponseEntity<Map<String, Object>> invalidParameter(Exception e, HttpServletRequest req) {
        return ErrorBodies.entity(ApiException.badRequest("VALIDATION_FAILED", "The request has an invalid parameter."),
                requestId(req));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, Object>> unreadable(HttpMessageNotReadableException e, HttpServletRequest req) {
        return ErrorBodies.entity(ApiException.badRequest("MALFORMED_REQUEST", "The request body is not valid JSON for this call."),
                requestId(req));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<Map<String, Object>> missingHeader(MissingRequestHeaderException e, HttpServletRequest req) {
        String header = e.getHeaderName();
        ApiException api = switch (header) {
            case "Idempotency-Key" -> ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED",
                    "This request needs an Idempotency-Key header.");
            case "X-Step-Up-Token" -> ApiException.forbidden("STEP_UP_REQUIRED", "Confirm with your MPIN to continue.");
            default -> ApiException.badRequest("MISSING_HEADER", "A required header is missing: " + header);
        };
        return ErrorBodies.entity(api, requestId(req));
    }

    @ExceptionHandler(MissingRequestCookieException.class)
    ResponseEntity<Map<String, Object>> missingCookie(MissingRequestCookieException e, HttpServletRequest req) {
        return ErrorBodies.entity(ApiException.unauthorized("SESSION_EXPIRED", "Your session has ended. Please sign in again."),
                requestId(req));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<Map<String, Object>> method(HttpRequestMethodNotSupportedException e, HttpServletRequest req) {
        return ErrorBodies.entity(new ApiException(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED",
                "This method is not allowed here."), requestId(req));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<Map<String, Object>> mediaType(HttpMediaTypeNotSupportedException e, HttpServletRequest req) {
        return ErrorBodies.entity(new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                "Send the request body as application/json."), requestId(req));
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<Map<String, Object>> notAcceptable(HttpMediaTypeNotAcceptableException e, HttpServletRequest req) {
        return ErrorBodies.entity(new ApiException(HttpStatus.NOT_ACCEPTABLE, "NOT_ACCEPTABLE",
                "This endpoint only returns application/json."), requestId(req));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<Map<String, Object>> noResource(NoResourceFoundException e, HttpServletRequest req) {
        return ErrorBodies.entity(ApiException.notFound("Page"), requestId(req));
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<Map<String, Object>> denied(AccessDeniedException e, HttpServletRequest req) {
        return ErrorBodies.entity(ApiException.forbidden("FORBIDDEN", "You don't have access to this."), requestId(req));
    }

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<Map<String, Object>> unauthenticated(AuthenticationException e, HttpServletRequest req) {
        return ErrorBodies.entity(ApiException.unauthorized("UNAUTHENTICATED", "Please sign in again."), requestId(req));
    }

    @ExceptionHandler({ObjectOptimisticLockingFailureException.class, PessimisticLockingFailureException.class})
    ResponseEntity<Map<String, Object>> concurrent(Exception e, HttpServletRequest req) {
        log.info("Concurrent update rejected: {}", e.getClass().getSimpleName());
        return ErrorBodies.entity(ApiException.conflict("CONCURRENT_UPDATE",
                "This changed while you were working. Refresh and try again."), requestId(req));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Map<String, Object>> integrity(DataIntegrityViolationException e, HttpServletRequest req) {
        // Constraint names and SQL stay in the log only.
        log.warn("Data integrity violation: {}", e.getMostSpecificCause().getMessage());
        return ErrorBodies.entity(ApiException.conflict("CONFLICT", "That conflicts with existing data."), requestId(req));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String, Object>> unexpected(Exception e, HttpServletRequest req) {
        log.error("Unhandled error", e);
        return ErrorBodies.entity(new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL",
                "Something went wrong on our side. Please try again."), requestId(req));
    }

    private static String requestId(HttpServletRequest req) {
        Object id = req.getAttribute(ClientInfo.REQUEST_ID_ATTRIBUTE);
        return id == null ? null : id.toString();
    }
}
