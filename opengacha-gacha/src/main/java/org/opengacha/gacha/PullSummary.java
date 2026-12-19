package org.opengacha.gacha;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.ItemId;
import org.opengacha.engine.PityTrigger;
import org.opengacha.engine.event.RollKind;

/** A pull from the player's history. */
public record PullSummary(
        UUID pullId,
        UUID batchId,
        @Nullable UUID parentPullId,
        BannerId banner,
        RollKind kind,
        ItemId item,
        int rarity,
        boolean featured,
        PityTrigger pityTriggered,
        @Nullable String outcome,
        Instant at) {}
