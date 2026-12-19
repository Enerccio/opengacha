package org.opengacha.config;

import java.util.List;
import java.util.Set;
import org.opengacha.common.id.BannerTypeId;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.Tag;
import org.opengacha.config.yaml.Location;

/**
 * A banner type (design §7.3): the pity pool its banners share, its tags, and what pulling costs.
 *
 * @param cost ways to pay for one pull, in order of preference, such as a ticket, then premium
 *     currency. A batch pays as many pulls as it can with the first, then the next. Empty: the
 *     banner cannot be pulled.
 * @param pullCounts how many pulls one request may make, such as 1 and 10
 */
public record BannerTypeDef(
        BannerTypeId id, PityPoolId pityPool, Set<Tag> tags, List<PullCost> cost, List<Integer> pullCounts, Location location) {

    public static final List<Integer> DEFAULT_PULL_COUNTS = List.of(1, 10);

    /** One way to pay for a pull. */
    public record PullCost(CurrencyId currency, long amount) {}

    public BannerTypeDef {
        tags = Set.copyOf(tags);
        cost = List.copyOf(cost);
        pullCounts = List.copyOf(pullCounts);
    }
}
