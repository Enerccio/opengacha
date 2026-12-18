package org.opengacha.server.account;

import java.util.List;
import org.opengacha.account.Session;
import org.opengacha.common.id.PlayerId;
import org.springframework.security.authentication.AbstractAuthenticationToken;

/** The Spring Security authentication of a request with a valid session token. */
public final class AuthenticatedPlayer extends AbstractAuthenticationToken {

    private static final long serialVersionUID = 1L;

    private final transient Session session;
    private final transient String token;

    AuthenticatedPlayer(Session session, String token) {
        super(List.of());
        this.session = session;
        this.token = token;
        setAuthenticated(true);
    }

    public PlayerId player() {
        return session.player();
    }

    public Session session() {
        return session;
    }

    String token() {
        return token;
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public Object getPrincipal() {
        return session.player();
    }
}
