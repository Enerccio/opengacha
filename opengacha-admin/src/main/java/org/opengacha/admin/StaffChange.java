package org.opengacha.admin;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A request to let somebody in, or to give them more, that a second admin decides.
 *
 * @param roles the roles they shall have; empty where the action does not change them
 */
public record StaffChange(UUID id, String name, Action action, Set<String> roles, String reason, Proposal.State state, String proposedBy,
        Instant proposedAt, @Nullable String decidedBy, @Nullable Instant decidedAt, @Nullable String decisionReason) {

    public enum Action { CREATE, ROLES, RESET_PASSWORD, ENABLE }

    /** @param setupCode for a new or forgotten password, to be passed on to the user; shown only now */
    public record Approved(StaffChange change, @Nullable String setupCode) {}

    public StaffChange {
        roles = Set.copyOf(roles);
    }
}
