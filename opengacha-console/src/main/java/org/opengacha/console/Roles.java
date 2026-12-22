package org.opengacha.console;

import com.vaadin.flow.spring.security.AuthenticationContext;

/** Who may do what in the console: the same roles and rules as in the admin API. Every role may look at everything. */
public final class Roles {

    /** Everything, including approving what others propose. */
    public static final String ADMIN = "ADMIN";

    /** Imports, approves and publishes the catalog and the campaigns. */
    public static final String CATALOG = "CATALOG";

    /** Helps players: grants, mail and account changes. */
    public static final String SUPPORT = "SUPPORT";

    private Roles() {}

    public static boolean catalog(AuthenticationContext authentication) {
        return authentication.hasAnyRole(CATALOG, ADMIN);
    }

    public static boolean support(AuthenticationContext authentication) {
        return authentication.hasAnyRole(SUPPORT, ADMIN);
    }

    public static boolean admin(AuthenticationContext authentication) {
        return authentication.hasRole(ADMIN);
    }
}
