package org.opengacha.server.admin;

import java.util.List;

/** What an admin may do through the API. Every role may read everything. */
public enum AdminRole {
    /** Looks, changes nothing. */
    VIEWER,
    /** Helps players: grants and mail within the role's limits, proposals, account changes. */
    SUPPORT,
    /** Runs the catalog and the campaigns: import, approve, publish, pause. */
    CATALOG,
    /** Everything, including approving what others propose. */
    ADMIN;

    /** Who may do what this role may do: itself and ADMIN. */
    static String[] orAdmin(AdminRole role) {
        return List.of(role.name(), ADMIN.name()).toArray(String[]::new);
    }
}
