package org.opengacha.server.account;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Predicate;
import org.opengacha.account.Session;
import org.opengacha.account.Sessions;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.id.PlayerId;
import org.opengacha.server.web.RequestLogContext;
import org.opengacha.server.web.RequestRates;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates {@code Authorization: Bearer <token>} against the session store. A missing or
 * invalid token leaves the request anonymous; endpoints that need a player then answer 401.
 */
final class SessionAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";

    private final Sessions sessions;
    private final Predicate<PlayerId> disabled;
    private final RequestRates rates;

    /** @param disabled whether an account is disabled now; asked on every request, so it works at once */
    SessionAuthenticationFilter(Sessions sessions, Predicate<PlayerId> disabled, RequestRates rates) {
        this.sessions = sessions;
        this.disabled = disabled;
        this.rates = rates;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            String token = header.substring(BEARER.length()).strip();
            Optional<Session> found = sessions.resolve(token);
            Optional<Duration> wait = found.isPresent() && !payment(request) ? rates.player(found.get().player()) : Optional.empty();
            if (wait.isPresent()) {
                Problems.tooMany(request, response, wait.get());
                return;
            }
            if (found.isPresent() && !openWhileDisabled(request) && disabled.test(found.get().player())) {
                Problems.write(request, response, new DomainError.AccountDisabled(), HttpStatus.FORBIDDEN, "Account disabled");
                return;
            }
            found.ifPresent(session -> {
                SecurityContextHolder.getContext().setAuthentication(new AuthenticatedPlayer(session, token));
                RequestLogContext.player(session.player());
            });
        }
        chain.doFilter(request, response);
    }

    /** Money already paid is always credited, and anyone can log out. */
    private static boolean openWhileDisabled(HttpServletRequest request) {
        return payment(request) || path(request).startsWith("/sessions");
    }

    private static boolean payment(HttpServletRequest request) {
        return request.getMethod().equals("POST") && path(request).startsWith("/payments/");
    }

    private static String path(HttpServletRequest request) {
        return request.getRequestURI().substring(request.getContextPath().length());
    }
}
