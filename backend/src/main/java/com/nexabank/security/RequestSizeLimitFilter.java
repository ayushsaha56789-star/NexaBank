package com.nexabank.security;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.nexabank.common.ApiException;
import com.nexabank.common.ErrorBodies;
import com.nexabank.config.NexaProperties;

/**
 * Caps request bodies at {@code nexa.request-max-bytes} (16 KB; no API call needs more). A
 * declared Content-Length over the cap is refused before reading; a chunked body is cut off
 * once it passes the cap, which fails the JSON parse.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestSizeLimitFilter extends OncePerRequestFilter {

    private final int max;

    public RequestSizeLimitFilter(NexaProperties props) {
        this.max = props.requestMaxBytes() > 0 ? props.requestMaxBytes() : 16_384;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long declared = request.getContentLengthLong();
        if (declared > max) {
            ErrorBodies.write(request, response, new ApiException(HttpStatus.CONTENT_TOO_LARGE,
                    "PAYLOAD_TOO_LARGE", "The request is too large."));
            return;
        }
        chain.doFilter(new Capped(request, max), response);
    }

    private static final class Capped extends HttpServletRequestWrapper {
        private final int max;
        private ServletInputStream stream;

        Capped(HttpServletRequest request, int max) {
            super(request);
            this.max = max;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (stream == null) {
                ServletInputStream in = super.getInputStream();
                stream = new ServletInputStream() {
                    private long read;

                    @Override
                    public int read() throws IOException {
                        int b = in.read();
                        if (b >= 0 && ++read > max) {
                            throw new IOException("Request body exceeds " + max + " bytes");
                        }
                        return b;
                    }

                    @Override
                    public int read(byte[] buf, int off, int len) throws IOException {
                        int n = in.read(buf, off, len);
                        if (n > 0) {
                            read += n;
                            if (read > max) {
                                throw new IOException("Request body exceeds " + max + " bytes");
                            }
                        }
                        return n;
                    }

                    @Override
                    public boolean isFinished() {
                        return in.isFinished();
                    }

                    @Override
                    public boolean isReady() {
                        return in.isReady();
                    }

                    @Override
                    public void setReadListener(ReadListener listener) {
                        in.setReadListener(listener);
                    }
                };
            }
            return stream;
        }
    }
}
