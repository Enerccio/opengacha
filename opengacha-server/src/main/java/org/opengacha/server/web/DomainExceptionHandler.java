package org.opengacha.server.web;

import java.net.URI;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.Set;
import org.jooq.exception.DataAccessException;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Turns a {@link DomainException} into an RFC 9457 problem response.
 *
 * <p>Clients should branch on the {@code code} property, which is stable. {@code detail} is for
 * humans and may change.
 *
 * <pre>
 * HTTP/1.1 422
 * Content-Type: application/problem+json
 *
 * { "type": "urn:opengacha:error:insufficient_funds", "title": "Insufficient funds", "status": 422,
 *   "detail": "Not enough premium: need 160, have 100", "code": "insufficient_funds",
 *   "currency": "premium", "required": 160, "available": 100, "requestId": "..." }
 * </pre>
 */
@RestControllerAdvice
public class DomainExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(DomainExceptionHandler.class);
    /** serialization failure, deadlock, lock timeout, too many connections */
    private static final Set<String> BUSY = Set.of("40001", "40P01", "55P03", "53300");
    private static final HttpStatusCode UNPROCESSABLE = HttpStatusCode.valueOf(422);

    @ExceptionHandler(DomainException.class)
    public ProblemDetail handle(DomainException exception) {
        DomainError error = exception.error();
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status(error), error.message());
        problem.setType(URI.create("urn:opengacha:error:" + error.code()));
        problem.setTitle(title(error));
        problem.setProperty("code", error.code());
        switch (error) {
            case DomainError.Validation validation -> problem.setProperty("field", validation.field());
            case DomainError.InsufficientFunds funds -> {
                problem.setProperty("currency", funds.currency().value());
                problem.setProperty("required", funds.required().value());
                problem.setProperty("available", funds.available().value());
            }
            case DomainError.InDebt debt -> {
                problem.setProperty("currency", debt.currency().value());
                problem.setProperty("owed", debt.owed().value());
            }
            case DomainError.Restricted restricted -> problem.setProperty("rule", restricted.rule());
            case DomainError.RateLimited limited -> problem.setProperty("retry_after_seconds", limited.retryAfter().toSeconds());
            case DomainError.AccountDisabled disabled -> {}
            case DomainError.Unavailable unavailable -> {}
            case DomainError.NotFound notFound -> problem.setProperty("entity", notFound.entity());
            case DomainError.Conflict conflict -> {}
            case DomainError.Forbidden forbidden -> {}
            case DomainError.Unauthenticated unauthenticated -> {}
        }
        String requestId = RequestLogContext.requestId();
        if (requestId != null) {
            problem.setProperty("requestId", requestId);
        }
        return problem;
    }

    /**
     * The database was too busy: no free connection, or a lock that took too long. Nothing was
     * changed, so the client may try again. Everything else is an error of ours.
     */
    @ExceptionHandler(DataAccessException.class)
    public ProblemDetail handle(DataAccessException exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLTransientConnectionException || cause instanceof SQLException sql && BUSY.contains(String.valueOf(sql.getSQLState()))) {
                LOG.warn("The database is too busy: {}", cause.getMessage());
                return handle(new DomainException(new DomainError.Unavailable("The server is busy; try again in a moment")));
            }
        }
        throw exception;
    }

    private static HttpStatusCode status(DomainError error) {
        return switch (error) {
            case DomainError.NotFound e -> HttpStatus.NOT_FOUND;
            case DomainError.Conflict e -> HttpStatus.CONFLICT;
            case DomainError.InsufficientFunds e -> UNPROCESSABLE;
            case DomainError.InDebt e -> HttpStatus.FORBIDDEN;
            case DomainError.Restricted e -> HttpStatus.FORBIDDEN;
            case DomainError.AccountDisabled e -> HttpStatus.FORBIDDEN;
            case DomainError.RateLimited e -> HttpStatus.TOO_MANY_REQUESTS;
            case DomainError.Unavailable e -> HttpStatus.SERVICE_UNAVAILABLE;
            case DomainError.Validation e -> HttpStatus.BAD_REQUEST;
            case DomainError.Forbidden e -> HttpStatus.FORBIDDEN;
            case DomainError.Unauthenticated e -> HttpStatus.UNAUTHORIZED;
        };
    }

    private static String title(DomainError error) {
        return switch (error) {
            case DomainError.NotFound e -> "Not found";
            case DomainError.Conflict e -> "Conflict";
            case DomainError.InsufficientFunds e -> "Insufficient funds";
            case DomainError.InDebt e -> "In debt";
            case DomainError.Restricted e -> "Not allowed here";
            case DomainError.AccountDisabled e -> "Account disabled";
            case DomainError.RateLimited e -> "Too many attempts";
            case DomainError.Unavailable e -> "Temporarily unavailable";
            case DomainError.Validation e -> "Invalid request";
            case DomainError.Forbidden e -> "Forbidden";
            case DomainError.Unauthenticated e -> "Unauthenticated";
        };
    }
}
