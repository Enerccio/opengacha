package org.opengacha.engine.event;

import java.util.List;
import java.util.Objects;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.RateTableId;
import org.opengacha.engine.RollResult;

/**
 * One roll with its context: the engine's part of the pull event (design §8.2). The gacha service
 * adds the pull and batch IDs, the region and the price snapshot.
 *
 * @param depth 0 for a paid pull; 1 for a secondary roll it triggered, and so on
 * @param fundedBy where the cost came from; a secondary roll inherits its parent's
 */
public record PullEvent(
        RollKind kind,
        int depth,
        BannerContext banner,
        RateTableId table,
        int tableVersion,
        PityPoolId pityPool,
        RollResult result,
        List<Funding> fundedBy) {

    public PullEvent {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(banner, "banner");
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(pityPool, "pityPool");
        Objects.requireNonNull(result, "result");
        fundedBy = List.copyOf(fundedBy);
        if (depth < 0 || (kind == RollKind.MAIN) != (depth == 0)) {
            throw new IllegalArgumentException("A main roll has depth 0 and a secondary roll depth 1 or more; got "
                    + kind + " at depth " + depth);
        }
    }
}
