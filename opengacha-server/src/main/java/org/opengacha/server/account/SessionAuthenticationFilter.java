package org.opengacha.server.account;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.opengacha.account.Sessions;
import org.opengacha.server.web.RequestLogContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates {@code Authorization: Bearer <token>} against the session store. A missing or
 * invalid token leaves the request anonymous; endpoints that need a player then answer 401.
 */
final class SessionAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";

    private final Sessions sessions;

    SessionAuthenticationFilter(Sessions sessions) {
        this.sessions = sessions;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            String token = header.substring(BEARER.length()).strip();
            sessions.resolve(token).ifPresent(session -> {
                SecurityContextHolder.getContext().setAuthentication(new AuthenticatedPlayer(session, token));
                RequestLogContext.player(session.player());
            });
        }
        chain.doFilter(request, response);
    }
}
