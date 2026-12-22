package org.opengacha.gacha;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.ItemId;
import org.opengacha.config.VersionRef;

/**
 * The result of one pull request: what was paid, and every roll in order.
 *
 * @param rates the rate table version the pulls used
 * @param bindingId the rate binding in effect, with its disclosure
 * @param target what the player aimed at; null for nothing
 */
public record PullBatch(
        UUID batchId, BannerId banner, VersionRef rates, long bindingId, @Nullable ItemId target, List<Payment> payments,
        List<PullResult> pulls, Instant at) {

    public PullBatch {
        payments = List.copyOf(payments);
        pulls = List.copyOf(pulls);
    }
}
