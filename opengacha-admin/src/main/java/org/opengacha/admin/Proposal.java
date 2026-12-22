package org.opengacha.admin;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.PlayerId;
import org.opengacha.rewards.GrantLine;

/**
 * A grant or mail that waits for, or got, a second admin's decision.
 *
 * @param title the mail's title; null for a grant
 */
public record Proposal(UUID id, PlayerId player, List<GrantLine> lines, @Nullable String title, @Nullable String body,
        @Nullable Instant expiresAt, @Nullable String reason, @Nullable String ticketRef, State state, String proposedBy, Instant proposedAt,
        @Nullable String decidedBy, @Nullable Instant decidedAt, @Nullable String decisionReason) {

    public enum State { PROPOSED, APPROVED, REJECTED }

    public Proposal {
        lines = List.copyOf(lines);
    }

    public boolean mail() {
        return title != null;
    }
}
