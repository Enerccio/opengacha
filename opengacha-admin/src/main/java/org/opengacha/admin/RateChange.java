package org.opengacha.admin;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.BannerId;
import org.opengacha.config.VersionRef;

/**
 * A request to give a published banner other rates in one region.
 *
 * @param region the region's code
 * @param effectiveFrom when the new rates start; null for as soon as it is approved
 * @param unfavourable what gets worse for players, compared with the rates in effect then; only for
 *     an open one. If there is anything, approving it takes a confirmation
 */
public record RateChange(UUID id, BannerId banner, String region, VersionRef table, @Nullable Instant effectiveFrom, String reason,
        Proposal.State state, String proposedBy, Instant proposedAt, @Nullable String decidedBy, @Nullable Instant decidedAt,
        @Nullable String decisionReason, List<String> unfavourable) {

    public RateChange {
        unfavourable = List.copyOf(unfavourable);
    }
}
