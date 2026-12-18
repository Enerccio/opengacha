package org.opengacha.simulator;

import java.util.List;
import java.util.OptionalInt;
import org.jspecify.annotations.Nullable;

/**
 * How many pulls it takes to reach a goal, such as the first featured item.
 *
 * @param expected the mean
 * @param worstCase the most pulls it can ever take, if pity bounds it; empty if it is unbounded
 */
public record PullsToGoal(double expected, int median, int p90, int p99, OptionalInt worstCase) {

    static PullsToGoal of(double expected, List<Double> reached, @Nullable Integer worstCase) {
        return new PullsToGoal(
                expected,
                percentile(reached, 0.5),
                percentile(reached, 0.9),
                percentile(reached, 0.99),
                worstCase == null ? OptionalInt.empty() : OptionalInt.of(worstCase));
    }

    private static int percentile(List<Double> reached, double quantile) {
        for (int i = 0; i < reached.size(); i++) {
            if (reached.get(i) >= quantile - 1e-12) {
                return i + 1;
            }
        }
        return reached.size();
    }
}
