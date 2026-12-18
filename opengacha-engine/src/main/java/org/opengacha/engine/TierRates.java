package org.opengacha.engine;

import java.util.List;
import org.opengacha.common.value.Ppm;
import org.opengacha.engine.table.PityRule;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;

/**
 * Each tier's rate for the next pull, in ppm, aligned with {@link RateTable#tiers()}.
 *
 * <p>Rates are given out from the highest rarity down. A tier gets its pity-adjusted rate, but
 * never more than the higher tiers have left. A tier at hard pity gets everything that is left
 * ("this tier or better"), so lower tiers get nothing. The remainder tier, always the lowest, gets
 * what is left at the end.
 */
record TierRates(int[] rates, PityTrigger[] triggers) {

    static TierRates of(RateTable table, PityState state) {
        List<Tier> tiers = table.tiers();
        int[] rates = new int[tiers.size()];
        PityTrigger[] triggers = new PityTrigger[tiers.size()];
        int remaining = Ppm.SCALE;
        for (int i = 0; i < tiers.size(); i++) {
            Tier tier = tiers.get(i);
            triggers[i] = PityTrigger.NONE;
            if (!(tier.base() instanceof TierBase.Fixed(Ppm base))) {
                continue;
            }
            PityRule pity = tier.pity();
            int rate;
            if (pity == null) {
                rate = Math.min(base.value(), remaining);
            } else {
                int pullNumber = state.get(pity.counter()) + 1;
                Integer hard = pity.hard();
                if (hard != null && pullNumber >= hard) {
                    rate = remaining;
                    triggers[i] = PityTrigger.HARD;
                } else {
                    Ppm raised = pity.curve().rate(base, pullNumber);
                    rate = Math.min(raised.value(), remaining);
                    if (raised.compareTo(base) > 0) {
                        triggers[i] = PityTrigger.SOFT;
                    }
                }
            }
            rates[i] = rate;
            remaining -= rate;
        }
        rates[tiers.size() - 1] = remaining;
        return new TierRates(rates, triggers);
    }
}
