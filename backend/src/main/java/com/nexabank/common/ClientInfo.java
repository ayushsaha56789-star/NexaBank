package com.nexabank.common;

import java.util.Locale;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Who is calling: client IP, user agent, a short device label and the request id.
 *
 * <p>The IP is {@link HttpServletRequest#getRemoteAddr()}. Behind a reverse proxy, Tomcat's
 * RemoteIpValve ({@code server.forward-headers-strategy=native}) sets it from X-Forwarded-For,
 * trusting internal proxy addresses only, so a client can't spoof it by sending the header.
 */
public record ClientInfo(String ip, String userAgent, String device, String requestId) {

    public static final String REQUEST_ID_ATTRIBUTE = "nexa.requestId";

    private static final ClientInfo NONE = new ClientInfo(null, null, null, null);

    public static ClientInfo of(HttpServletRequest request) {
        String ua = truncate(request.getHeader("User-Agent"), 255);
        Object rid = request.getAttribute(REQUEST_ID_ATTRIBUTE);
        return new ClientInfo(truncate(request.getRemoteAddr(), 45), ua, deviceLabel(ua),
                rid == null ? null : rid.toString());
    }

    /** The current request's client, or all-null outside a request (startup, scheduled jobs). */
    public static ClientInfo current() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes sra) {
            return of(sra.getRequest());
        }
        return NONE;
    }

    /** "Chrome on Windows"-style label from a user agent; good enough for a device list. */
    static String deviceLabel(String ua) {
        if (ua == null || ua.isBlank()) {
            return "Unknown device";
        }
        String s = ua.toLowerCase(Locale.ROOT);
        String browser = s.contains("edg/") ? "Edge"
                : s.contains("opr/") || s.contains("opera") ? "Opera"
                : s.contains("firefox/") ? "Firefox"
                : s.contains("chrome/") || s.contains("crios/") ? "Chrome"
                : s.contains("safari/") ? "Safari"
                : s.contains("curl/") ? "curl"
                : "Browser";
        String os = s.contains("android") ? "Android"
                : s.contains("iphone") || s.contains("ipad") ? "iOS"
                : s.contains("windows") ? "Windows"
                : s.contains("mac os") || s.contains("macintosh") ? "macOS"
                : s.contains("linux") ? "Linux"
                : null;
        return os == null ? browser : browser + " on " + os;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
