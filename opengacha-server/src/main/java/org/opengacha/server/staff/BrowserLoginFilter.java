package org.opengacha.server.staff;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.opengacha.common.error.DomainException;
import org.springframework.security.core.Authentication;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Signing in on another site: {@code <login>/start/<id>} sends the browser there, and it comes
 * back to {@code <login>/callback/<id>}.
 */
public final class BrowserLoginFilter extends OncePerRequestFilter {

    private static final String ATTEMPT = BrowserLoginFilter.class.getName();

    private final StaffLogins logins;
    private final URI base;
    private final String loginPath;
    private final String home;
    private final Function<StaffMember, Authentication> authentication;

    private record Started(String login, StaffLogin.Attempt attempt) {}

    /**
     * @param base the console's address as browsers see it
     * @param loginPath the login page, such as {@code /console/login}
     * @param home where to go once signed in
     */
    public BrowserLoginFilter(StaffLogins logins, URI base, String loginPath, String home, Function<StaffMember, Authentication> authentication) {
        this.logins = logins;
        this.base = base;
        this.loginPath = loginPath;
        this.home = home;
        this.authentication = authentication;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        for (StaffLogin.Browser login : logins.browser()) {
            if (request.getMethod().equals("GET") && path.equals(loginPath + "/start/" + login.id())) {
                start(login, request, response);
                return;
            }
            if (request.getMethod().equals("GET") && path.equals(loginPath + "/callback/" + login.id())) {
                finish(login, request, response);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private void start(StaffLogin.Browser login, HttpServletRequest request, HttpServletResponse response) throws IOException {
        URI callback = URI.create(base.toString().replaceAll("/+$", "") + loginPath + "/callback/" + login.id());
        StaffLogin.Attempt attempt = new StaffLogin.Attempt(callback, Secrets.next(), Secrets.next());
        request.getSession(true).setAttribute(ATTEMPT, new Started(login.id(), attempt));
        response.sendRedirect(login.start(attempt).toString());
    }

    private void finish(StaffLogin.Browser login, HttpServletRequest request, HttpServletResponse response) throws IOException {
        HttpSession session = request.getSession(false);
        Started started = session == null ? null : (Started) session.getAttribute(ATTEMPT);
        String state = request.getParameter("state");
        Optional<StaffMember> member = Optional.empty();
        if (started != null) {
            session.removeAttribute(ATTEMPT); // one try each
            // otherwise somebody could sign this browser in as themselves
            if (started.login().equals(login.id()) && state != null && MessageDigest.isEqual(state.getBytes(StandardCharsets.UTF_8),
                    started.attempt().state().getBytes(StandardCharsets.UTF_8))) {
                Map<String, String> parameters = new LinkedHashMap<>();
                request.getParameterMap().forEach((name, values) -> parameters.put(name, values[0]));
                try {
                    member = logins.finish(login, started.attempt(), parameters);
                } catch (DomainException e) {
                    member = Optional.empty(); // logged where it happened
                }
            }
        }
        if (member.isEmpty()) {
            response.sendRedirect(request.getContextPath() + loginPath + "?error");
            return;
        }
        ConsoleSessions.signIn(authentication.apply(member.get()), request, response);
        response.sendRedirect(request.getContextPath() + home);
    }
}
