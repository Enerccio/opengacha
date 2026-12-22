package org.opengacha.config.disclosure;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntToDoubleFunction;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.value.Ppm;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.LongRunRates;
import org.opengacha.engine.ItemProbability;
import org.opengacha.engine.Probabilities;
import org.opengacha.engine.ProbabilityTable;
import org.opengacha.engine.event.BannerContext;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.rules.Action;
import org.opengacha.engine.rules.ItemCatalog;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.rules.Rule;
import org.opengacha.engine.rules.RuleGroup;
import org.opengacha.engine.run.PullSetup;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.PityCurve;
import org.opengacha.engine.table.PityRule;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;
import org.opengacha.simulator.ExactAnalysis;
import org.opengacha.simulator.ItemRate;
import org.opengacha.simulator.PullsToGoal;
import org.opengacha.simulator.SecondaryRate;
import org.opengacha.simulator.SimulatedAnalysis;
import org.opengacha.simulator.StateLimitException;

/**
 * Everything a player is told about a banner's odds.
 *
 * @param tiers per rarity: base rate, long-run rate with pity, pity thresholds, featured share
 * @param items every obtainable item with its exact base probability per pull
 * @param featured how many pulls the top-tier featured item takes; null if the top tier has none
 * @param secondaryRolls free extra rolls the reward rules trigger, with their own odds
 * @param pullRewards the reward rules in words
 * @param simulation how the long-run figures were simulated; null when they are exact
 */
public record Disclosure(
        String rateTable,
        int version,
        String contentHash,
        List<TierOdds> tiers,
        List<ItemOdds> items,
        @Nullable FeaturedOdds featured,
        List<SecondaryOdds> secondaryRolls,
        List<RewardLine> pullRewards,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Simulation simulation) {

    /**
     * Options for building a disclosure.
     *
     * @param maxStates the most pity states an exact analysis may build (see {@code StateBound})
     * @param players simulated players, for tables with {@code long_run_rates: simulated}
     * @param pullsPerPlayer each simulated player's pulls (raised past the worst case when needed)
     */
    public record Options(long maxStates, int players, int pullsPerPlayer) {

        public static final Options DEFAULT = new Options(ExactAnalysis.DEFAULT_MAX_STATES, 2_000, 2_000);

        public Options {
            if (maxStates < 1 || players < 2 || pullsPerPlayer < 1) {
                throw new IllegalArgumentException("Need a state limit, at least two players and one pull each");
            }
        }
    }

    /**
     * How simulated figures were produced, so anyone can reproduce them.
     *
     * @param seed derived from the rate table's content hash
     */
    public record Simulation(int players, int pullsPerPlayer, long seed) {}

    /** @param targetAfterPoints for a tier whose target the player chooses: after so many other results the next one is the target */
    public record TierOdds(
            int rarity,
            int basePpm,
            int consolidatedPpm,
            @Nullable Integer softPityStart,
            @Nullable Integer softPityStepPpm,
            @Nullable Integer hardPity,
            @Nullable Integer featuredSharePpm,
            @Nullable Integer guaranteeAfterLosses,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Integer consolidatedMarginPpm,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Integer targetAfterPoints) {}

    public record ItemOdds(
            String item, String category, int rarity, boolean featured, List<String> sources,
            String numerator, String denominator, int ppm) {}

    /** Pulls to the top-tier featured item, for a player starting from no pity. */
    public record FeaturedOdds(BigDecimal expectedPulls, int median, int p90, int p99, @Nullable Integer worstCase) {}

    public record SecondaryOdds(String rateTable, int version, String trigger, int triggerPpm, List<SecondaryItemOdds> items) {}

    /** An item of a secondary roll: its chance per secondary roll, and per main pull. */
    public record SecondaryItemOdds(
            String item, String category, int rarity, String numerator, String denominator, int perRollPpm, int perPullPpm) {}

    public record RewardLine(String group, String applies, String when, String reward) {}

    public Disclosure {
        tiers = List.copyOf(tiers);
        items = List.copyOf(items);
        secondaryRolls = List.copyOf(secondaryRolls);
        pullRewards = List.copyOf(pullRewards);
    }

    /**
     * Builds the disclosure of a configured rate table.
     *
     * @param funding how pulls are paid for; reward rules (and so secondary roll trigger rates) can
     *     depend on it
     */
    public static Disclosure of(ConfiguredTable configured, BannerContext banner, ItemCatalog catalog, List<Funding> funding) {
        return of(configured, banner, catalog, funding, Options.DEFAULT);
    }

    /**
     * As {@link #of(ConfiguredTable, BannerContext, ItemCatalog, List)}, with explicit options.
     *
     * @throws StateLimitException if the table asks for exact rates and its pity chain could exceed
     *     {@code options.maxStates()}
     */
    public static Disclosure of(ConfiguredTable configured, BannerContext banner, ItemCatalog catalog, List<Funding> funding,
            Options options) {
        RateTable table = configured.table();
        RewardRuleSet rules = configured.rules();
        ProbabilityTable base = Probabilities.base(table);
        PullSetup setup = new PullSetup(banner, table, rules, catalog);
        IntToDoubleFunction tierRate;
        IntToDoubleFunction tierMargin;
        Supplier<PullsToGoal> featuredPulls;
        List<SecondaryRate> secondaryRates;
        Simulation simulation = null;
        int topRarity = table.tiers().getFirst().rarity();
        if (configured.longRunRates() == LongRunRates.SIMULATED) {
            long seed = new BigInteger(configured.hash().substring(0, 16), 16).longValue();
            SimulatedAnalysis analysis = SimulatedAnalysis.of(setup, funding, options.players(), options.pullsPerPlayer(), seed);
            tierRate = analysis::tierRate;
            tierMargin = analysis::tierRateMargin;
            featuredPulls = analysis::pullsToFeatured;
            secondaryRates = analysis.secondaryRates();
            simulation = new Simulation(options.players(), analysis.pullsPerPlayer(), seed);
        } else {
            ExactAnalysis analysis = ExactAnalysis.of(setup, funding, null, options.maxStates());
            tierRate = analysis::tierRate;
            tierMargin = null;
            featuredPulls = () -> analysis.pullsTo(result -> result.rarity() == topRarity && result.featured());
            secondaryRates = analysis.secondaryRates();
        }

        int fixedTotal = 0;
        for (Tier tier : table.tiers()) {
            if (tier.base() instanceof TierBase.Fixed(Ppm rate)) {
                fixedTotal += rate.value();
            }
        }
        List<TierOdds> tiers = new ArrayList<>();
        for (Tier tier : table.tiers()) {
            int basePpm = tier.base() instanceof TierBase.Fixed(Ppm rate) ? rate.value() : Ppm.SCALE - fixedTotal;
            PityRule pity = tier.pity();
            Integer softStart = null;
            Integer softStep = null;
            if (pity != null) {
                switch (pity.curve()) {
                    case PityCurve.Linear linear -> {
                        softStart = linear.start();
                        softStep = linear.step().value();
                    }
                    case PityCurve.Table curve -> softStart = curve.rates().firstKey();
                    case PityCurve.None none -> {}
                }
            }
            Distribution.RateUp rateUp = switch (tier.distribution()) {
                case Distribution.RateUp found -> found;
                case Distribution.Targeted targeted -> targeted.inner();
                default -> null;
            };
            tiers.add(new TierOdds(tier.rarity(), basePpm, ppm(tierRate.applyAsDouble(tier.rarity())), softStart, softStep,
                    pity == null ? null : pity.hard(),
                    rateUp == null ? null : rateUp.featuredShare().value(),
                    rateUp == null || rateUp.guarantee() == null ? null : rateUp.guarantee().afterLosses(),
                    tierMargin == null ? null : ppm(tierMargin.applyAsDouble(tier.rarity())),
                    tier.distribution() instanceof Distribution.Targeted targeted ? targeted.pointsToGuarantee() : null));
        }

        List<ItemOdds> items = base.items().stream().map(Disclosure::itemOdds).toList();

        int top = table.tiers().getFirst().rarity();
        FeaturedOdds featured = null;
        if (base.items().stream().anyMatch(item -> item.rarity() == top && item.featured())) {
            PullsToGoal goal = featuredPulls.get();
            featured = new FeaturedOdds(BigDecimal.valueOf(goal.expected()).setScale(2, RoundingMode.HALF_UP),
                    goal.median(), goal.p90(), goal.p99(),
                    goal.worstCase().isPresent() ? goal.worstCase().getAsInt() : null);
        }

        List<SecondaryOdds> secondary = new ArrayList<>();
        List<RewardLine> rewards = new ArrayList<>();
        if (rules != null) {
            Map<String, String> triggers = new LinkedHashMap<>();
            Map<String, Action.Roll> rolls = new LinkedHashMap<>();
            for (RuleGroup group : rules.groups()) {
                for (Rule rule : group.rules()) {
                    String when = Describe.condition(rule.when());
                    rewards.add(new RewardLine(group.id(),
                            group.match() == RuleGroup.Match.ALL ? "every matching rule" : "first matching rule",
                            when, String.join(", ", rule.actions().stream().map(Describe::action).toList())));
                    for (Action action : rule.actions()) {
                        if (action instanceof Action.Roll roll) {
                            String key = roll.table().id().value();
                            triggers.merge(key, when, (a, b) -> a + "; or " + b);
                            rolls.putIfAbsent(key, roll);
                        }
                    }
                }
            }
            for (SecondaryRate rate : secondaryRates) {
                Action.Roll roll = rolls.get(rate.table().value());
                if (roll == null) {
                    continue; // rolled by a nested rule set; disclosed with that table
                }
                Map<String, Double> perPull = new LinkedHashMap<>();
                for (ItemRate item : rate.items()) {
                    perPull.put(item.item().value(), item.rate());
                }
                List<SecondaryItemOdds> secondaryItems = Probabilities.base(roll.table()).items().stream()
                        .map(item -> new SecondaryItemOdds(item.item().value(), item.category().value(), item.rarity(),
                                item.probability().numerator().toString(), item.probability().denominator().toString(),
                                item.probability().ppm(), ppm(perPull.getOrDefault(item.item().value(), 0.0))))
                        .toList();
                secondary.add(new SecondaryOdds(roll.table().id().value(), roll.table().version(),
                        triggers.get(rate.table().value()), ppm(rate.triggerRate()), secondaryItems));
            }
        }
        return new Disclosure(table.id().value(), table.version(), configured.hash(), tiers, items, featured, secondary, rewards,
                simulation);
    }

    private static ItemOdds itemOdds(ItemProbability item) {
        return new ItemOdds(item.item().value(), item.category().value(), item.rarity(), item.featured(), item.sources(),
                item.probability().numerator().toString(), item.probability().denominator().toString(),
                item.probability().ppm());
    }

    private static int ppm(double rate) {
        return (int) Math.round(rate * Ppm.SCALE);
    }
}
