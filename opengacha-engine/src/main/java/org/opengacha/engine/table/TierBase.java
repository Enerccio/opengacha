package org.opengacha.engine.table;

import java.util.Objects;
import org.opengacha.common.value.Ppm;

/** A tier's base rate: a fixed probability, or whatever the other tiers leave over. */
public sealed interface TierBase {

    /** The filler tier. Exactly one tier has it, and it must be the lowest rarity. */
    TierBase REMAINDER = new Remainder();

    static TierBase fixed(int ppm) {
        return new Fixed(new Ppm(ppm));
    }

    record Fixed(Ppm rate) implements TierBase {

        public Fixed {
            Objects.requireNonNull(rate, "rate");
        }
    }

    record Remainder() implements TierBase {}
}
