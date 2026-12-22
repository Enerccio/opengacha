package org.opengacha.server.staff;

import java.util.Set;
import org.opengacha.common.id.Actor;
import org.opengacha.server.admin.AdminRole;

/**
 * An operator, as one of the logins knows them.
 *
 * @param name recorded with everything they do. The same name is the same person, whichever login
 *     it comes from, and so cannot approve its own work
 * @param login the login that vouches for them
 * @param version changes when sessions from before must end; 0 if the login has no such thing
 */
public record StaffMember(String name, Set<AdminRole> roles, String login, int version) {

    public StaffMember {
        roles = Set.copyOf(roles);
        if (roles.isEmpty()) {
            throw new IllegalArgumentException("Somebody without a role is not staff");
        }
    }

    public Actor actor() {
        return new Actor(name);
    }
}
