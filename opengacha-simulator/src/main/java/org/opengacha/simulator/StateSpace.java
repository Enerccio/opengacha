package org.opengacha.simulator;

import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.value.Ppm;
import org.opengacha.engine.PityState;
import org.opengacha.engine.table.Branch;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.Guarantee;
import org.opengacha.engine.table.PityCurve;
import org.opengacha.engine.table.PityRule;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;

/**
 * Maps pity states onto a finite set. A counter above the point where the table stops telling
 * values apart (hard pity, a saturated curve, a due guarantee) behaves the same at any higher value,
 * so it is clamped there. Counters the table doesn't read are dropped.
 */
final class StateSpace {

    private final Map<CounterKey, Integer> clamps = new HashMap<>();

    StateSpace(RateTable table) {
        for (Tier tier : table.tiers()) {
            PityRule pity = tier.pity();
            if (pity != null && tier.base() instanceof TierBase.Fixed(Ppm base)) {
                clamps.put(pity.counter(), pityClamp(base, pity));
            }
            collect(tier.distribution());
        }
    }

    /**
     * How many distinct values each counter can take in the chain (its clamp + 1), largest first.
     * Their product bounds the number of states.
     */
    Map<CounterKey, Integer> ranges() {
        Map<CounterKey, Integer> ranges = new java.util.LinkedHashMap<>();
        clamps.entrySet().stream()
                .sorted(Map.Entry.<CounterKey, Integer>comparingByValue().reversed()
                        .thenComparing(entry -> entry.getKey().value()))
                .forEach(entry -> ranges.put(entry.getKey(), entry.getValue() + 1));
        return ranges;
    }

    /** The product of {@link #ranges()}: at least as many as the reachable states. Saturates at {@link Long#MAX_VALUE}. */
    long bound() {
        long bound = 1;
        for (int range : ranges().values()) {
            try {
                bound = Math.multiplyExact(bound, range);
            } catch (ArithmeticException e) {
                return Long.MAX_VALUE;
            }
        }
        return bound;
    }

    /** The pull number by which this tier's pity makes it certain; null if it never does. */
    static @Nullable Integer certainBy(Ppm base, PityRule pity) {
        try {
            return pityClamp(base, pity) + 1;
        } catch (IllegalStateException e) {
            return null;
        }
    }

    PityState canonical(PityState state) {
        Map<CounterKey, Integer> values = new HashMap<>();
        clamps.forEach((counter, clamp) -> values.put(counter, Math.min(state.get(counter), clamp)));
        return new PityState(values);
    }

    /** The highest counter value that still behaves differently from the next one. */
    private static int pityClamp(Ppm base, PityRule pity) {
        int clamp = Integer.MAX_VALUE;
        if (pity.hard() != null) {
            clamp = pity.hard() - 1;
        }
        switch (pity.curve()) {
            case PityCurve.None none -> {}
            case PityCurve.Linear linear -> {
                // pull number at which the curve reaches certainty
                long saturation = linear.start() + (long) Math.ceil((double) (Ppm.SCALE - base.value()) / linear.step().value()) - 1;
                clamp = (int) Math.min(clamp, Math.max(0, saturation - 1));
            }
            case PityCurve.Table curve -> clamp = Math.min(clamp, curve.rates().lastKey() - 1);
        }
        if (clamp == Integer.MAX_VALUE) {
            throw new IllegalStateException("Pity on counter " + pity.counter() + " never stops changing");
        }
        return clamp;
    }

    private void collect(Distribution distribution) {
        switch (distribution) {
            case Distribution.Uniform uniform -> {}
            case Distribution.Split split -> {
                for (Branch branch : split.branches()) {
                    guarantee(branch.guarantee());
                    collect(branch.then());
                }
            }
            case Distribution.RateUp rateUp -> guarantee(rateUp.guarantee());
            case Distribution.Targeted targeted -> {
                clamps.put(targeted.points(), targeted.pointsToGuarantee());
                guarantee(targeted.inner().guarantee());
            }
        }
    }

    private void guarantee(Guarantee guarantee) {
        if (guarantee != null) {
            clamps.put(guarantee.counter(), guarantee.afterLosses());
        }
    }
}
