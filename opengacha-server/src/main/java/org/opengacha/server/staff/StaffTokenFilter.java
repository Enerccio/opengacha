package org.opengacha.server.staff;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.function.Function;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.server.account.Problems;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Bearer tokens of the admin API that are not in the configuration: our sessions, and other logins' tokens. */
public final class StaffTokenFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";

    private final StaffLogins logins;
    private final StaffSessions sessions;
    private final Function<StaffMember, Authentication> authentication;

    public StaffTokenFilter(StaffLogins logins, StaffSessions sessions, Function<StaffMember, Authentication> authentication) {
        this.logins = logins;
        this.sessions = sessions;
        this.authentication = authentication;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (SecurityContextHolder.getContext().getAuthentication() == null && header != null
                && header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            String token = header.substring(BEARER.length()).strip();
            try {
                Optional<StaffMember> member = StaffSessions.issued(token) ? sessions.find(token) : logins.token(token, request.getRemoteAddr());
                member.ifPresent(found -> SecurityContextHolder.getContext().setAuthentication(authentication.apply(found)));
            } catch (DomainException e) {
                switch (e.error()) {
                    case DomainError.RateLimited limited -> {
                        response.setHeader("Retry-After", String.valueOf(limited.retryAfter().toSeconds()));
                        Problems.write(request, response, limited, HttpStatus.TOO_MANY_REQUESTS, "Too many attempts");
                    }
                    case DomainError.Unavailable unavailable ->
                        Problems.write(request, response, unavailable, HttpStatus.SERVICE_UNAVAILABLE, "Temporarily unavailable");
                    default -> throw e;
                }
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
