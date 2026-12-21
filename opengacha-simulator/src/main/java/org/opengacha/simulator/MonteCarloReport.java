package org.opengacha.simulator;

import java.util.Arrays;
import java.util.Map;
import java.util.OptionalDouble;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.RateTableId;
import org.opengacha.engine.RollResult;

/**
 * Totals of a Monte Carlo run.
 *
 * @param pullsToGoal for each player, the main pull (1-based) that first satisfied the goal; 0 if
 *     it never did. Players appear in index order.
 */
public record MonteCarloReport(
        long players,
        long pulls,
        Map<Integer, Long> tiers,
        Map<Integer, Long> featuredByTier,
        Map<ItemId, Long> items,
        Map<CurrencyId, Long> currencies,
        Map<RateTableId, Long> secondaryRolls,
        Map<ItemId, Long> secondaryItems,
        int[] pullsToGoal,
        Map<Integer, Long> tierSquares,
        Map<RateTableId, Map<ItemId, Long>> secondaryItemsByTable,
        Map<ItemId, RollResult> secondaryResults) {

    public MonteCarloReport {
        tiers = Map.copyOf(tiers);
        featuredByTier = Map.copyOf(featuredByTier);
        items = Map.copyOf(items);
        currencies = Map.copyOf(currencies);
        secondaryRolls = Map.copyOf(secondaryRolls);
        secondaryItems = Map.copyOf(secondaryItems);
        pullsToGoal = pullsToGoal.clone();
        tierSquares = Map.copyOf(tierSquares);
        Map<RateTableId, Map<ItemId, Long>> byTable = new java.util.HashMap<>();
        secondaryItemsByTable.forEach((table, counts) -> byTable.put(table, Map.copyOf(counts)));
        secondaryItemsByTable = Map.copyOf(byTable);
        secondaryResults = Map.copyOf(secondaryResults);
    }

    /**
     * The margin of error of {@link #tierRate}, at 95 % confidence. Players are independent, so the
     * spread of their own rates measures the error; pulls within one player are not independent
     * (pity links them), so the pulls are not counted as separate samples.
     */
    public double tierRateMargin(int rarity) {
        if (players < 2) {
            return Double.NaN;
        }
        double perPlayer = (double) pulls / players;
        double mean = tierRate(rarity);
        double sumSquares = tierSquares.getOrDefault(rarity, 0L) / (perPlayer * perPlayer);
        double variance = Math.max(0, (sumSquares - players * mean * mean) / (players - 1));
        return 1.96 * Math.sqrt(variance / players);
    }

    public double tierRate(int rarity) {
        return (double) tiers.getOrDefault(rarity, 0L) / pulls;
    }

    public double featuredShare(int rarity) {
        long tier = tiers.getOrDefault(rarity, 0L);
        return tier == 0 ? 0 : (double) featuredByTier.getOrDefault(rarity, 0L) / tier;
    }

    public double itemRate(ItemId item) {
        return (double) items.getOrDefault(item, 0L) / pulls;
    }

    public double currencyPerPull(CurrencyId currency) {
        return (double) currencies.getOrDefault(currency, 0L) / pulls;
    }

    public double secondaryItemRate(ItemId item) {
        return (double) secondaryItems.getOrDefault(item, 0L) / pulls;
    }

    /** Mean pulls to the goal, over the players who reached it. */
    public OptionalDouble meanPullsToGoal() {
        return Arrays.stream(pullsToGoal).filter(pulls -> pulls > 0).average();
    }

    /** Share of players who never reached the goal. */
    public double neverReachedGoal() {
        return (double) Arrays.stream(pullsToGoal).filter(pulls -> pulls == 0).count() / players;
    }

    /** The pulls by which this share of the players who reached the goal had reached it. */
    public int pullsToGoalPercentile(double quantile) {
        int[] reached = Arrays.stream(pullsToGoal).filter(pulls -> pulls > 0).sorted().toArray();
        if (reached.length == 0) {
            throw new IllegalStateException("No player reached the goal");
        }
        int index = (int) Math.ceil(quantile * reached.length) - 1;
        return reached[Math.max(0, Math.min(index, reached.length - 1))];
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof MonteCarloReport report
                && players == report.players
                && pulls == report.pulls
                && tiers.equals(report.tiers)
                && featuredByTier.equals(report.featuredByTier)
                && items.equals(report.items)
                && currencies.equals(report.currencies)
                && secondaryRolls.equals(report.secondaryRolls)
                && secondaryItems.equals(report.secondaryItems)
                && Arrays.equals(pullsToGoal, report.pullsToGoal)
                && tierSquares.equals(report.tierSquares)
                && secondaryItemsByTable.equals(report.secondaryItemsByTable);
    }

    @Override
    public int hashCode() {
        return Long.hashCode(pulls) * 31 + Arrays.hashCode(pullsToGoal);
    }
}
