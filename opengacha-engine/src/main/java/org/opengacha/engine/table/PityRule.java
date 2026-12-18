package org.opengacha.engine.table;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CounterKey;

/**
 * A tier's pity: the counter of pulls since the tier was last hit, an optional soft-pity curve,
 * and an optional hard pity.
 *
 * @param hard the pull number at which the tier is certain ("this tier or better"); null for none.
 *     Compared with {@code >=}, so a counter above a lowered hard pity triggers it on the next pull.
 */
public record PityRule(CounterKey counter, @Nullable Integer hard, PityCurve curve) {

    public PityRule {
        Objects.requireNonNull(counter, "counter");
        Objects.requireNonNull(curve, "curve");
        if (hard != null && hard < 1) {
            throw new IllegalArgumentException("Hard pity must be pull 1 or later, got: " + hard);
        }
    }

    /** Hard pity only, no soft pity. */
    public static PityRule hard(CounterKey counter, int hard) {
        return new PityRule(counter, hard, new PityCurve.None());
    }
}
