package org.opengacha.catalog;

import java.util.List;
import org.opengacha.config.BannerTypeDef;

/**
 * What pulling on a banner type costs.
 *
 * @param cost ways to pay for one pull, in order of preference
 * @param pullCounts how many pulls one request may make
 */
public record PullPricing(List<BannerTypeDef.PullCost> cost, List<Integer> pullCounts) {

    public PullPricing {
        cost = List.copyOf(cost);
        pullCounts = List.copyOf(pullCounts);
    }
}
