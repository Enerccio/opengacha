package org.opengacha.simulator;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.value.Ppm;
import org.opengacha.engine.RollResult;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.run.PullSetup;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.PityRule;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;

/**
 * Long-run figures for a banner whose pity chain is too large to solve exactly: a fixed-seed Monte
 * Carlo run, with a margin of error for each rate. The worst case is not simulated: it is the bound
 * that hard pity and the guarantee prove ({@link #featuredWorstCase}), or none.
 *
 * <p>Each simulated player starts with no pity, so rates read slightly below the true long-run
 * rate over a short horizon; the horizon is therefore kept well past the worst case.
 */
public final class SimulatedAnalysis {

    private final MonteCarloReport report;
    private final int topRarity;
    private final OptionalInt worstCase;
    private final long seed;
    private final int pullsPerPlayer;

    private SimulatedAnalysis(MonteCarloReport report, int topRarity, OptionalInt worstCase, long seed, int pullsPerPlayer) {
        this.report = report;
        this.topRarity = topRarity;
        this.worstCase = worstCase;
        this.seed = seed;
        this.pullsPerPlayer = pullsPerPlayer;
    }

    /**
     * @param pullsPerPlayer the horizon; raised to four times the worst case when that is longer
     */
    public static SimulatedAnalysis of(PullSetup setup, List<Funding> funding, int players, int pullsPerPlayer, long seed) {
        Objects.requireNonNull(setup, "setup");
        RateTable table = setup.table();
        int top = table.tiers().getFirst().rarity();
        OptionalInt worst = featuredWorstCase(table);
        int horizon = worst.isPresent() ? Math.max(pullsPerPlayer, 4 * worst.getAsInt()) : pullsPerPlayer;
        MonteCarloReport report = MonteCarlo.run(setup, funding, null, players, horizon, seed,
                result -> result.rarity() == top && result.featured());
        return new SimulatedAnalysis(report, top, worst, seed, horizon);
    }

    /**
     * The most pulls a player can need for a featured item of the top tier, when hard pity and the
     * guarantee prove a limit: the pull by which the tier is certain, times one more than the losses
     * the guarantee allows (once if every hit is featured). Empty when nothing proves a limit.
     */
    public static OptionalInt featuredWorstCase(RateTable table) {
        Tier top = table.tiers().getFirst();
        PityRule pity = top.pity();
        if (pity == null || !(top.base() instanceof TierBase.Fixed fixed)) {
            return OptionalInt.empty();
        }
        Integer certain = StateSpace.certainBy(fixed.rate(), pity);
        if (certain == null) {
            return OptionalInt.empty();
        }
        Distribution.RateUp rateUp = switch (top.distribution()) {
            case Distribution.RateUp found -> found;
            case Distribution.Targeted targeted -> targeted.inner();
            default -> null;
        };
        if (rateUp == null) {
            return OptionalInt.empty();
        }
        if (rateUp.featuredShare().value() == Ppm.SCALE) {
            return OptionalInt.of(certain);
        }
        if (rateUp.guarantee() == null) {
            return OptionalInt.empty();
        }
        return OptionalInt.of(Math.multiplyExact(certain, rateUp.guarantee().afterLosses() + 1));
    }

    public MonteCarloReport report() {
        return report;
    }

    public long seed() {
        return seed;
    }

    public int pullsPerPlayer() {
        return pullsPerPlayer;
    }

    public double tierRate(int rarity) {
        return report.tierRate(rarity);
    }

    /** Half-width of the 95 % confidence interval of {@link #tierRate}. */
    public double tierRateMargin(int rarity) {
        return report.tierRateMargin(rarity);
    }

    /** Pulls to a featured item of the top tier; the worst case is the proven bound, not simulated. */
    public PullsToGoal pullsToFeatured() {
        double expected = report.meanPullsToGoal().orElse(Double.NaN);
        return new PullsToGoal(expected, report.pullsToGoalPercentile(0.5), report.pullsToGoalPercentile(0.9),
                report.pullsToGoalPercentile(0.99), worstCase);
    }

    public int topRarity() {
        return topRarity;
    }

    /** Secondary rolls: how often each table is rolled per main pull, and each item per main pull. */
    public List<SecondaryRate> secondaryRates() {
        List<SecondaryRate> rates = new ArrayList<>();
        report.secondaryRolls().forEach((table, count) -> {
            List<ItemRate> items = new ArrayList<>();
            for (Map.Entry<ItemId, Long> entry : report.secondaryItemsByTable().getOrDefault(table, Map.of()).entrySet()) {
                RollResult result = report.secondaryResults().get(entry.getKey());
                items.add(new ItemRate(entry.getKey(), result.category(), result.rarity(), result.featured(),
                        (double) entry.getValue() / report.pulls()));
            }
            items.sort(Comparator.comparingInt(ItemRate::rarity).reversed()
                    .thenComparing(ItemRate::rate, Comparator.reverseOrder()));
            rates.add(new SecondaryRate(table, (double) count / report.pulls(), items));
        });
        rates.sort(Comparator.comparing(rate -> rate.table().value()));
        return rates;
    }
}
