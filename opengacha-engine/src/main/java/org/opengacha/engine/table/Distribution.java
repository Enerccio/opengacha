package org.opengacha.engine.table;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.value.Ppm;

/**
 * How the item is chosen once a tier is hit. A closed set: a new mechanic is a new case, added on
 * purpose, never an ad-hoc option.
 */
public sealed interface Distribution {

    /** Pick a pool by weight, then an item in it by weight. */
    record Uniform(List<WeightedPool> pools) implements Distribution {

        public Uniform {
            pools = WeightedPool.requireValid(pools, "Uniform distribution");
        }
    }

    /**
     * Weighted branches, each with its own distribution, e.g. character or weapon inside one tier.
     * Branch shares add up to 100 %.
     *
     * @param prioritized when several branch guarantees are due at once, the first listed wins.
     *     Required when that can happen.
     */
    record Split(List<Branch> branches, boolean prioritized) implements Distribution {

        public Split {
            branches = List.copyOf(branches);
        }

        public static Split of(Branch... branches) {
            return new Split(List.of(branches), false);
        }
    }

    /**
     * Featured items or off-rate pools: 50/50, 75/25, or always featured.
     *
     * @param featuredShare chance of a featured item; 100 % means always featured
     * @param guarantee after this many off-rate results, the next result is featured; null for none
     * @param featured one or more featured items; the share is split among them by weight
     * @param offRate where non-featured results come from; required unless the share is 100 %
     */
    record RateUp(Ppm featuredShare, @Nullable Guarantee guarantee, List<FeaturedItem> featured, @Nullable OffRate offRate)
            implements Distribution {

        public RateUp {
            Objects.requireNonNull(featuredShare, "featuredShare");
            if (featuredShare.isZero()) {
                throw new IllegalArgumentException("Featured share must be above 0");
            }
            featured = List.copyOf(featured);
            if (featured.isEmpty()) {
                throw new IllegalArgumentException("A rate-up needs at least one featured item");
            }
            long total = featured.stream().mapToLong(FeaturedItem::weight).sum();
            if (total > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Total weight of featured items is too large: " + total);
            }
        }

        /** The featured items, in listed order. */
        public Set<ItemId> featuredItems() {
            Set<ItemId> items = new LinkedHashSet<>();
            featured.forEach(entry -> items.add(entry.item()));
            return items;
        }
    }

    /**
     * A rate-up where the player picks one featured item as their target. Every result that is not
     * the target adds a point; once the points reach {@code pointsToGuarantee}, the next roll here
     * gives the target. Without a chosen target, it behaves like {@code inner} and points stay as
     * they are.
     */
    record Targeted(RateUp inner, CounterKey points, int pointsToGuarantee) implements Distribution {

        public Targeted {
            Objects.requireNonNull(inner, "inner");
            Objects.requireNonNull(points, "points");
            if (pointsToGuarantee < 1) {
                throw new IllegalArgumentException("Points to guarantee must be at least 1, got: " + pointsToGuarantee);
            }
        }
    }

    /** A single pool with weight 1, or several pools with weight 1 each. */
    static Uniform uniform(Pool... pools) {
        return new Uniform(Arrays.stream(pools).map(WeightedPool::of).toList());
    }
}
