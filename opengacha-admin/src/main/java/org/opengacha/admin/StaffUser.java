package org.opengacha.admin;

import java.util.Set;

/**
 * An operator who signs in with a password.
 *
 * @param roles the names of their roles
 * @param passwordSet false until they have used their setup code
 * @param version goes up with every change; a session from before is no longer valid
 */
public record StaffUser(String name, Set<String> roles, boolean passwordSet, boolean disabled, int version) {

    public StaffUser {
        roles = Set.copyOf(roles);
    }
}
