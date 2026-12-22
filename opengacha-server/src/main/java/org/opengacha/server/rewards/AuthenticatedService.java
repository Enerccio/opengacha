package org.opengacha.server.rewards;

import java.util.List;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** The Spring Security authentication of a request from a game service. */
final class AuthenticatedService extends AbstractAuthenticationToken {

    private static final long serialVersionUID = 1L;

    private final String name;

    AuthenticatedService(String name) {
        super(List.of());
        this.name = name;
        setAuthenticated(true);
    }

    /** The one grant source it may use. */
    String source() {
        return "service:" + name;
    }

    Actor actor() {
        return new Actor(source());
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public Object getPrincipal() {
        return source();
    }

    static AuthenticatedService current() {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof AuthenticatedService service) {
            return service;
        }
        throw new DomainException(new DomainError.Unauthenticated("A valid service token is required"));
    }
}
