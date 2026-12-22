package org.opengacha.server.admin;

import java.util.Set;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/** The Spring Security authentication of a request from an admin. */
final class AuthenticatedAdmin extends AbstractAuthenticationToken {

    private static final long serialVersionUID = 1L;

    private final String name;
    private final transient Set<AdminRole> roles;

    AuthenticatedAdmin(String name, Set<AdminRole> roles) {
        super(roles.stream().map(role -> new SimpleGrantedAuthority("ROLE_" + role.name())).toList());
        this.name = name;
        this.roles = roles;
        setAuthenticated(true);
    }

    Actor actor() {
        return new Actor(name);
    }

    Set<AdminRole> roles() {
        return roles;
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public Object getPrincipal() {
        return name;
    }

    static AuthenticatedAdmin current() {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof AuthenticatedAdmin admin) {
            return admin;
        }
        throw new DomainException(new DomainError.Unauthenticated("A valid admin token is required"));
    }
}
