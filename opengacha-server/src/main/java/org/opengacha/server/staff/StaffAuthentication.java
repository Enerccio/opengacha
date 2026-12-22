package org.opengacha.server.staff;

import java.time.Instant;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/** A signed-in operator of the console. */
public final class StaffAuthentication extends AbstractAuthenticationToken {

    private static final long serialVersionUID = 1L;

    private final transient StaffMember member;
    private final Instant since;

    public StaffAuthentication(StaffMember member, Instant since) {
        super(member.roles().stream().map(role -> new SimpleGrantedAuthority("ROLE_" + role.name())).toList());
        this.member = member;
        this.since = since;
        setAuthenticated(true);
    }

    public StaffMember member() {
        return member;
    }

    public Instant since() {
        return since;
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public Object getPrincipal() {
        return member.name();
    }
}
