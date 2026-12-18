package org.opengacha.engine.table;

import java.util.Arrays;
import java.util.List;

/**
 * What a rate-up gives when it does not land on a featured item: a weighted list of pools.
 *
 * @param excludeFeatured remove the featured items from these pools, so they can't come up on a
 *     lost rate-up; on by default
 */
public record OffRate(List<WeightedPool> pools, boolean excludeFeatured) {

    public OffRate {
        pools = WeightedPool.requireValid(pools, "Off-rate");
    }

    /** Pools with weight 1 each, featured items excluded. */
    public static OffRate of(Pool... pools) {
        return new OffRate(Arrays.stream(pools).map(WeightedPool::of).toList(), true);
    }
}
