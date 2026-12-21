package org.opengacha.simulator;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.RateTableId;
import org.opengacha.common.random.SeededRandomSource;
import org.opengacha.engine.RollResult;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.rules.Grant;
import org.opengacha.engine.run.BatchResult;
import org.opengacha.engine.run.PityStates;
import org.opengacha.engine.run.PullRecord;
import org.opengacha.engine.run.PullRunner;
import org.opengacha.engine.run.PullSetup;

/**
 * Simulates many players pulling on a banner, through the real engine, reward rules and secondary
 * rolls.
 *
 * <p>Each player starts with empty pity and gets its own random sequence, derived from the seed
 * and the player's index. Rates are therefore what fresh players see over {@code pullsPerPlayer}
 * pulls: over a short horizon they read a little below the long-run rates of {@link ExactAnalysis},
 * because pity has not had time to build up. Players run in parallel and their totals are summed, so the report is
 * the same whatever the scheduling.
 */
public final class MonteCarlo {

    private MonteCarlo() {}

    /**
     * @param funding where each pull's cost comes from
     * @param target the players' chosen target for a targeted table; null for none
     * @param goal a main roll that counts as reaching the goal, e.g. a featured result
     */
    public static MonteCarloReport run(
            PullSetup setup,
            List<Funding> funding,
            @Nullable ItemId target,
            int players,
            int pullsPerPlayer,
            long seed,
            Predicate<RollResult> goal) {
        Objects.requireNonNull(setup, "setup");
        if (players < 1 || pullsPerPlayer < 1) {
            throw new IllegalArgumentException("Need at least one player and one pull");
        }
        List<List<Funding>> onePull = List.of(List.copyOf(funding));
        int[] pullsToGoal = new int[players];
        Totals totals = IntStream.range(0, players)
                .parallel()
                .mapToObj(player -> {
                    Totals playerTotals = new Totals();
                    SeededRandomSource random = new SeededRandomSource(SeededRandomSource.derive(seed, player));
                    PityStates states = PityStates.EMPTY;
                    for (int pull = 1; pull <= pullsPerPlayer; pull++) {
                        BatchResult result = PullRunner.run(setup, states, onePull, random, target);
                        states = result.states();
                        PullRecord record = result.pulls().getFirst();
                        playerTotals.add(record);
                        if (pullsToGoal[player] == 0 && goal.test(record.event().result())) {
                            pullsToGoal[player] = pull;
                        }
                    }
                    playerTotals.tiers.forEach((rarity, count) -> playerTotals.tierSquares.put(rarity, count * count));
                    return playerTotals;
                })
                .reduce(new Totals(), Totals::merge);
        return new MonteCarloReport(players, (long) players * pullsPerPlayer, totals.tiers, totals.featured,
                totals.items, totals.currencies, totals.secondaryRolls, totals.secondaryItems, pullsToGoal,
                totals.tierSquares, totals.secondaryByTable, totals.secondaryResults);
    }

    private static final class Totals {
        final Map<Integer, Long> tiers = new HashMap<>();
        final Map<Integer, Long> featured = new HashMap<>();
        final Map<ItemId, Long> items = new HashMap<>();
        final Map<CurrencyId, Long> currencies = new HashMap<>();
        final Map<RateTableId, Long> secondaryRolls = new HashMap<>();
        final Map<ItemId, Long> secondaryItems = new HashMap<>();
        // per player, the square of each tier's count (summed over players when merged): for the margin of error
        final Map<Integer, Long> tierSquares = new HashMap<>();
        final Map<RateTableId, Map<ItemId, Long>> secondaryByTable = new HashMap<>();
        final Map<ItemId, RollResult> secondaryResults = new HashMap<>();

        void add(PullRecord main) {
            RollResult result = main.event().result();
            tiers.merge(result.rarity(), 1L, Long::sum);
            if (result.featured()) {
                featured.merge(result.rarity(), 1L, Long::sum);
            }
            items.merge(result.item(), 1L, Long::sum);
            for (PullRecord record : main.flatten()) {
                if (record != main) {
                    secondaryRolls.merge(record.event().table(), 1L, Long::sum);
                    secondaryItems.merge(record.event().result().item(), 1L, Long::sum);
                    secondaryByTable.computeIfAbsent(record.event().table(), table -> new HashMap<>())
                            .merge(record.event().result().item(), 1L, Long::sum);
                    secondaryResults.putIfAbsent(record.event().result().item(), record.event().result());
                }
                for (Grant grant : record.grants()) {
                    if (grant instanceof Grant.CurrencyGrant currency) {
                        currencies.merge(currency.currency(), currency.amount().value(), Long::sum);
                    }
                }
            }
        }

        Totals merge(Totals other) {
            Totals merged = new Totals();
            for (Totals source : List.of(this, other)) {
                source.tiers.forEach((key, value) -> merged.tiers.merge(key, value, Long::sum));
                source.featured.forEach((key, value) -> merged.featured.merge(key, value, Long::sum));
                source.items.forEach((key, value) -> merged.items.merge(key, value, Long::sum));
                source.currencies.forEach((key, value) -> merged.currencies.merge(key, value, Long::sum));
                source.secondaryRolls.forEach((key, value) -> merged.secondaryRolls.merge(key, value, Long::sum));
                source.secondaryItems.forEach((key, value) -> merged.secondaryItems.merge(key, value, Long::sum));
                source.tierSquares.forEach((key, value) -> merged.tierSquares.merge(key, value, Long::sum));
                source.secondaryByTable.forEach((table, counts) -> counts.forEach((item, value) -> merged.secondaryByTable
                        .computeIfAbsent(table, key -> new HashMap<>()).merge(item, value, Long::sum)));
                source.secondaryResults.forEach(merged.secondaryResults::putIfAbsent);
            }
            return merged;
        }
    }
}
