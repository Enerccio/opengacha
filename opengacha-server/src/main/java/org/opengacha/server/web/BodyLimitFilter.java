package org.opengacha.server.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.opengacha.common.error.DomainError;
import org.opengacha.server.account.Problems;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Refuses JSON bodies that are too large before anything reads them. Tomcat has no limit of its own
 * for them. The endpoints read no other type, except store notifications, which have their own limit.
 */
final class BodyLimitFilter extends OncePerRequestFilter {

    private static final String IMPORT = "/admin/catalog/import";

    private final long limit;
    private final long importLimit;

    BodyLimitFilter(LimitsProperties limits) {
        this.limit = limits.body();
        this.importLimit = limits.imported();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String type = request.getContentType();
        if (type == null || !type.toLowerCase(Locale.ROOT).contains("json")) {
            chain.doFilter(request, response);
            return;
        }
        long max = request.getRequestURI().substring(request.getContextPath().length()).equals(IMPORT) ? importLimit : limit;
        long length = request.getContentLengthLong();
        if (length < 0) { // chunked: the length shows only while reading
            byte[] body = request.getInputStream().readNBytes(Math.toIntExact(max + 1));
            length = body.length;
            request = new Buffered(request, body);
        }
        if (length > max) {
            response.setHeader("Connection", "close"); // nobody reads the rest
            Problems.write(request, response, new DomainError.Validation("body", "must be at most " + max + " bytes"),
                    HttpStatus.CONTENT_TOO_LARGE, "Request too large");
            return;
        }
        chain.doFilter(request, response);
    }

    /** A request whose body was read already. */
    private static final class Buffered extends HttpServletRequestWrapper {

        private final ByteArrayInputStream body;

        Buffered(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = new ByteArrayInputStream(body);
        }

        @Override
        public ServletInputStream getInputStream() {
            return new ServletInputStream() {
                @Override
                public int read() {
                    return body.read();
                }

                @Override
                public int read(byte[] into, int offset, int length) {
                    return body.read(into, offset, length);
                }

                @Override
                public boolean isFinished() {
                    return body.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("asynchronous reading");
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
