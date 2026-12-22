package org.opengacha.server.account;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import org.opengacha.server.web.RequestRates;
import org.springframework.web.filter.OncePerRequestFilter;

/** Limits what an address may do without a session: creating accounts and logging in. */
final class AddressRateFilter extends OncePerRequestFilter {

    private static final Set<String> OPEN = Set.of("/accounts", "/accounts/directory", "/sessions");

    private final RequestRates rates;

    AddressRateFilter(RequestRates rates) {
        this.rates = rates;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getMethod().equals("POST") && OPEN.contains(request.getRequestURI().substring(request.getContextPath().length()))) {
            Optional<Duration> wait = rates.address(request.getRemoteAddr());
            if (wait.isPresent()) {
                Problems.tooMany(request, response, wait.get());
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
