package com.nexabank.security;

import java.io.IOException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

import com.nexabank.common.ApiException;
import com.nexabank.common.ErrorBodies;

/** 401 and 403 from the security chain, in the API's JSON error shape. */
final class JsonSecurityHandlers implements AuthenticationEntryPoint, AccessDeniedHandler {

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException e)
            throws IOException {
        // A bearer challenge without the error description, which could hint at what failed.
        response.setHeader("WWW-Authenticate", "Bearer");
        ErrorBodies.write(request, response, ApiException.unauthorized("UNAUTHENTICATED", "Please sign in again."));
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException e)
            throws IOException {
        ErrorBodies.write(request, response, ApiException.forbidden("FORBIDDEN", "You don't have access to this."));
    }
}
