package com.nexabank.common;

import java.util.Map;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Replaces Spring Boot's /error page for failures outside MVC (a filter, an unmapped path, a
 * container error), so they get the same JSON shape and never a stack trace or whitelabel page.
 */
@RestController
public class ApiErrorController implements ErrorController {

    @RequestMapping("/error")
    ResponseEntity<Map<String, Object>> error(HttpServletRequest request) {
        Object code = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        HttpStatus status = HttpStatus.resolve(code instanceof Integer i ? i : 500);
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        ApiException e = switch (status) {
            case NOT_FOUND -> ApiException.notFound("Page");
            case UNAUTHORIZED -> ApiException.unauthorized("UNAUTHENTICATED", "Please sign in again.");
            case FORBIDDEN -> ApiException.forbidden("FORBIDDEN", "You don't have access to this.");
            case METHOD_NOT_ALLOWED -> new ApiException(status, "METHOD_NOT_ALLOWED", "This method is not allowed here.");
            case CONTENT_TOO_LARGE -> new ApiException(status, "PAYLOAD_TOO_LARGE", "The request is too large.");
            case BAD_REQUEST -> ApiException.badRequest("BAD_REQUEST", "The request could not be understood.");
            default -> status.is4xxClientError()
                    ? new ApiException(status, "REQUEST_REJECTED", "The request was rejected.")
                    : new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL",
                            "Something went wrong on our side. Please try again.");
        };
        Object rid = request.getAttribute(ClientInfo.REQUEST_ID_ATTRIBUTE);
        return ErrorBodies.entity(e, rid == null ? null : rid.toString());
    }
}
