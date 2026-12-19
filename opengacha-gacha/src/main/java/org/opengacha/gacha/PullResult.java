package org.opengacha.gacha;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.ItemId;
import org.opengacha.engine.PityTrigger;
import org.opengacha.engine.event.RollKind;
import org.opengacha.inventory.ItemAcquired;

/**
 * One roll and what came of it.
 *
 * @param acquisition what the item was to the account; null for categories that are never
 *     acquired
 * @param rewards what the reward rules granted for this roll
 * @param secondary rolls this roll's rules triggered, in order
 */
public record PullResult(
        UUID pullId,
        @Nullable UUID parentPullId,
        RollKind kind,
        int depth,
        ItemId item,
        CategoryId category,
        int rarity,
        boolean featured,
        PityTrigger pityTriggered,
        @Nullable ItemAcquired acquisition,
        List<RewardGrant> rewards,
        List<PullResult> secondary) {

    public PullResult {
        rewards = List.copyOf(rewards);
        secondary = List.copyOf(secondary);
    }
}
