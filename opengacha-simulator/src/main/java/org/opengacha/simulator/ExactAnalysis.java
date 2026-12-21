package org.opengacha.simulator;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.RateTableId;
import org.opengacha.engine.PityState;
import org.opengacha.engine.RollResult;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.event.PullEvent;
import org.opengacha.engine.event.RollKind;
import org.opengacha.engine.rules.Action;
import org.opengacha.engine.rules.Evaluation;
import org.opengacha.engine.rules.Grant;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.rules.RuleEvaluator;
import org.opengacha.engine.run.PullSetup;
import org.opengacha.engine.table.RateTable;

/**
 * Exact long-run figures for a banner, from a Markov chain over the pity counters.
 *
 * <p>Every per-pull probability comes from the engine's exact odds, so the only approximation is
 * the floating-point solution of the chain (converged to about 1e-12). Long-run rates are the
 * stationary distribution of the chain; expected rewards per pull apply the reward rules to every
 * possible roll, weighted by how often it happens.
 *
 * <p>Secondary rolls are modelled with their own table's chain, which only moves when they are
 * triggered. This is exact unless a secondary table shares a pity pool with its parent; the Monte
 * Carlo simulation covers that case.
 */
public final class ExactAnalysis {

    private static final int MAX_PULLS_TO_GOAL = 1_000_000;

    /** The default limit on the states of one chain: see {@link StateBound}. */
    public static final long DEFAULT_MAX_STATES = 250_000;

    private final PityChain chain;
    private final double[] stationary;
    private final Map<Integer, Double> tierRates = new TreeMap<>(Comparator.reverseOrder());
    private final Map<Integer, Double> featuredRates = new TreeMap<>(Comparator.reverseOrder());
    private final Map<String, ItemRate> itemRates = new LinkedHashMap<>();
    private final Map<CurrencyId, Double> currencyPerPull = new TreeMap<>(Comparator.comparing(CurrencyId::value));
    private final Map<ItemId, Double> itemGrantsPerPull = new TreeMap<>(Comparator.comparing(ItemId::value));
    private final Map<RateTableId, SecondaryAccumulator> secondary = new LinkedHashMap<>();

    private ExactAnalysis(
            PullSetup setup,
            RateTable table,
            @Nullable RewardRuleSet rules,
            int depth,
            List<Funding> funding,
            @Nullable ItemId target,
            long maxStates,
            Map<Object, ExactAnalysis> cache) {
        this.chain = new PityChain(table, target, PityState.EMPTY, maxStates);
        this.stationary = chain.stationary();
        Map<RollResult, Evaluation> evaluations = new HashMap<>();
        for (int state = 0; state < chain.size(); state++) {
            double stateWeight = stationary[state];
            if (stateWeight == 0) {
                continue;
            }
            for (PityChain.Edge edge : chain.edges(state)) {
                double weight = stateWeight * edge.probability();
                RollResult result = edge.result();
                tierRates.merge(result.rarity(), weight, Double::sum);
                if (result.featured()) {
                    featuredRates.merge(result.rarity(), weight, Double::sum);
                }
                itemRates.merge(result.rarity() + "/" + result.item(),
                        new ItemRate(result.item(), result.category(), result.rarity(), result.featured(), weight),
                        (a, b) -> new ItemRate(a.item(), a.category(), a.rarity(), a.featured() || b.featured(),
                                a.rate() + b.rate()));
                if (rules != null) {
                    Evaluation evaluation = evaluations.computeIfAbsent(result,
                            key -> RuleEvaluator.evaluate(rules, event(setup, table, depth, key, funding), setup.catalog()));
                    apply(evaluation, weight, setup, depth, funding, maxStates, cache);
                }
            }
        }
    }

    /**
     * Analyse a banner for players whose pulls are all funded the same way.
     *
     * @param funding where each pull's cost comes from; reward rules may depend on it
     * @param target the player's chosen target for a targeted table; null for none
     */
    public static ExactAnalysis of(PullSetup setup, List<Funding> funding, @Nullable ItemId target) {
        return of(setup, funding, target, DEFAULT_MAX_STATES);
    }

    /**
     * As {@link #of(PullSetup, List, ItemId)}, with a limit on the states of each chain (the
     * banner's table and every secondary table).
     *
     * @throws StateLimitException before building a chain whose {@link StateBound} exceeds the
     *     limit, or if a chain grows past it anyway
     */
    public static ExactAnalysis of(PullSetup setup, List<Funding> funding, @Nullable ItemId target, long maxStates) {
        Objects.requireNonNull(setup, "setup");
        return new ExactAnalysis(setup, setup.table(), setup.rules(), 0, List.copyOf(funding), target, maxStates,
                new IdentityHashMap<>());
    }

    private void apply(Evaluation evaluation, double weight, PullSetup setup, int depth, List<Funding> funding,
            long maxStates, Map<Object, ExactAnalysis> cache) {
        for (Grant grant : evaluation.grants()) {
            switch (grant) {
                case Grant.CurrencyGrant currency ->
                    currencyPerPull.merge(currency.currency(), weight * currency.amount().value(), Double::sum);
                case Grant.ItemGrant item -> itemGrantsPerPull.merge(item.item(), weight * item.count(), Double::sum);
            }
        }
        for (Evaluation.SecondaryRoll roll : evaluation.rolls()) {
            Action.Roll action = roll.roll();
            ExactAnalysis nested = cache.computeIfAbsent(action, key -> new ExactAnalysis(
                    setup, action.table(), action.rules(), depth + 1, funding, null, maxStates, cache));
            secondary.computeIfAbsent(action.table().id(), id -> new SecondaryAccumulator()).add(weight, nested);
            nested.currencyPerPull.forEach((currency, amount) -> currencyPerPull.merge(currency, weight * amount, Double::sum));
            nested.itemGrantsPerPull.forEach((item, count) -> itemGrantsPerPull.merge(item, weight * count, Double::sum));
            nested.secondary.forEach((id, accumulator) ->
                    secondary.computeIfAbsent(id, key -> new SecondaryAccumulator()).addScaled(weight, accumulator));
        }
    }

    private static PullEvent event(PullSetup setup, RateTable table, int depth, RollResult result, List<Funding> funding) {
        return new PullEvent(depth == 0 ? RollKind.MAIN : RollKind.SECONDARY, depth, setup.banner(), table.id(),
                table.version(), table.pityPool(), result, funding);
    }

    /** Number of distinct pity states in the chain. */
    public int states() {
        return chain.size();
    }

    /** Long-run share of pulls that hit this tier. */
    public double tierRate(int rarity) {
        return tierRates.getOrDefault(rarity, 0.0);
    }

    /** Of the results in this tier, the long-run share that are featured. */
    public double featuredShare(int rarity) {
        double tier = tierRate(rarity);
        return tier == 0 ? 0 : featuredRates.getOrDefault(rarity, 0.0) / tier;
    }

    /** Every item's long-run share of pulls, highest rarity first, then by rate. */
    public List<ItemRate> itemRates() {
        return itemRates.values().stream()
                .sorted(Comparator.comparingInt(ItemRate::rarity).reversed()
                        .thenComparing(ItemRate::rate, Comparator.reverseOrder())
                        .thenComparing(rate -> rate.item().value()))
                .toList();
    }

    /** Expected currency granted by reward rules per main pull, secondary rolls included. */
    public Map<CurrencyId, Double> currencyPerPull() {
        return Map.copyOf(currencyPerPull);
    }

    /** Expected items granted by reward rules per main pull (not the rolled items), secondary rolls included. */
    public Map<ItemId, Double> itemGrantsPerPull() {
        return Map.copyOf(itemGrantsPerPull);
    }

    /** Each secondary roll table, per main pull. */
    public List<SecondaryRate> secondaryRates() {
        List<SecondaryRate> rates = new ArrayList<>();
        secondary.forEach((id, accumulator) -> rates.add(accumulator.toRate(id)));
        return rates;
    }

    /** Pulls needed from a fresh state (all counters 0) until a roll satisfies {@code goal}. */
    public PullsToGoal pullsTo(Predicate<RollResult> goal) {
        return pullsTo(goal, PityState.EMPTY);
    }

    /** Pulls needed from {@code start} until a roll satisfies {@code goal}. */
    public PullsToGoal pullsTo(Predicate<RollResult> goal, PityState start) {
        return chain.pullsTo(goal, start, MAX_PULLS_TO_GOAL);
    }

    private static final class SecondaryAccumulator {
        private double triggerRate;
        private final Map<String, ItemRate> items = new LinkedHashMap<>();

        void add(double weight, ExactAnalysis nested) {
            triggerRate += weight;
            for (ItemRate rate : nested.itemRates.values()) {
                merge(rate, weight * rate.rate());
            }
        }

        void addScaled(double weight, SecondaryAccumulator other) {
            triggerRate += weight * other.triggerRate;
            for (ItemRate rate : other.items.values()) {
                merge(rate, weight * rate.rate());
            }
        }

        private void merge(ItemRate rate, double value) {
            items.merge(rate.rarity() + "/" + rate.item(),
                    new ItemRate(rate.item(), rate.category(), rate.rarity(), rate.featured(), value),
                    (a, b) -> new ItemRate(a.item(), a.category(), a.rarity(), a.featured(), a.rate() + b.rate()));
        }

        SecondaryRate toRate(RateTableId id) {
            return new SecondaryRate(id, triggerRate, items.values().stream()
                    .sorted(Comparator.comparingInt(ItemRate::rarity).reversed()
                            .thenComparing(ItemRate::rate, Comparator.reverseOrder()))
                    .toList());
        }
    }
}
