package org.opengacha.server.account;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.opengacha.common.error.DomainError;
import org.opengacha.server.web.RequestLogContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import tools.jackson.databind.json.JsonMapper;

/** Error responses written by security filters, in the RFC 9457 shape DomainExceptionHandler produces. */
public final class Problems {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private Problems() {}

    /** 429: more requests than allowed. */
    static void tooMany(HttpServletRequest request, HttpServletResponse response, Duration wait) throws IOException {
        response.setHeader("Retry-After", String.valueOf(wait.toSeconds()));
        write(request, response, new DomainError.RateLimited(wait), HttpStatus.TOO_MANY_REQUESTS, "Too many attempts");
    }

    public static void write(HttpServletRequest request, HttpServletResponse response, DomainError error, HttpStatus status, String title)
            throws IOException {
        Map<String, Object> problem = new LinkedHashMap<>();
        problem.put("type", "urn:opengacha:error:" + error.code());
        problem.put("title", title);
        problem.put("status", status.value());
        problem.put("detail", error.message());
        problem.put("instance", request.getRequestURI());
        problem.put("code", error.code());
        String requestId = RequestLogContext.requestId();
        if (requestId != null) {
            problem.put("requestId", requestId);
        }
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write(JSON.writeValueAsString(problem));
    }
}
