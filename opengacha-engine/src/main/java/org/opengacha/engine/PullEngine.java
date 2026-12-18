package org.opengacha.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.random.RandomSource;
import org.opengacha.engine.table.RateTable;

/**
 * The roll engine: a pure function of the rate table, the pity state and the random values.
 *
 * <h2>A pull, step by step</h2>
 * <ol>
 *   <li><b>Tier.</b> Each tier's rate is computed from its base rate and pity (see {@code
 *       TierRates}). Every pity counter of the table goes up by one, then the hit tier's resets set
 *       counters back to 0.
 *   <li><b>Distribution.</b> The hit tier's distribution is walked: split branches, featured or
 *       off-rate, then the item. Due guarantees force their branch without a draw.
 * </ol>
 *
 * <h2>Randomness contract</h2>
 * Draws are made in the order of the steps above, depth first. A choice between two or more
 * candidates takes exactly one {@code nextInt(total weight)}, mapped onto the candidates in listed
 * order; a choice with one candidate takes no draw. So:
 * <ul>
 *   <li>tier: {@code nextInt(1_000_000)}, tiers from the highest rarity down, unless one tier is certain;
 *   <li>split branch: {@code nextInt(1_000_000)} over the shares, unless a guarantee is due;
 *   <li>rate-up: {@code nextInt(1_000_000)}, below the featured share means featured, unless a
 *       guarantee is due or the share is 100 %;
 *   <li>featured item: {@code nextInt(total featured weight)} if there are two or more;
 *   <li>pool: {@code nextInt(total pool weight)} if there are two or more;
 *   <li>item: {@code nextInt(total item weight)} if the pool has two or more eligible items.
 * </ul>
 * This is part of the engine's API: tests script these draws, and changing it changes the results
 * of seeded simulations.
 */
public final class PullEngine {

    private PullEngine() {}

    /** One pull without a chosen target. */
    public static PullOutcome pull(RateTable table, PityState state, RandomSource random) {
        return pull(table, state, random, null);
    }

    /**
     * One pull.
     *
     * @param target the player's chosen target for targeted distributions; null for none
     * @throws IllegalArgumentException if the target can't be chosen in this table
     */
    public static PullOutcome pull(RateTable table, PityState state, RandomSource random, @Nullable ItemId target) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(random, "random");
        requireTargetable(table, target);
        return Roller.roll(table, state, target, new RandomChooser(random));
    }

    /**
     * Several pulls in a row, each starting from the state the one before left. The same as calling
     * {@link #pull} {@code count} times.
     */
    public static List<PullOutcome> pullMany(
            RateTable table, PityState state, RandomSource random, int count, @Nullable ItemId target) {
        if (count < 1) {
            throw new IllegalArgumentException("Pull count must be at least 1, got: " + count);
        }
        List<PullOutcome> outcomes = new ArrayList<>(count);
        PityState current = state;
        for (int i = 0; i < count; i++) {
            PullOutcome outcome = pull(table, current, random, target);
            outcomes.add(outcome);
            current = outcome.state();
        }
        return List.copyOf(outcomes);
    }

    static void requireTargetable(RateTable table, @Nullable ItemId target) {
        if (target != null && !table.targetableItems().contains(target)) {
            throw new IllegalArgumentException(
                    target + " can't be chosen as a target in rate table " + table.id()
                            + "; choices: " + table.targetableItems());
        }
    }
}
