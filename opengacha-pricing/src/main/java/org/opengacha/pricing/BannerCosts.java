package org.opengacha.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.config.BannerTypeDef;
import tools.jackson.databind.JsonNode;

/**
 * What a banner's odds mean in money (design §13.2): the average and the worst-case cost of its
 * top featured item, and the average cost of an item of each rarity.
 *
 * @param currency the currency the pulls are counted in: the last way to pay that has a money price
 * @param expectedFeatured null if no item is featured
 * @param worstCaseFeatured null if there is no worst case: nothing guarantees the item
 */
public record BannerCosts(CurrencyId currency, long perPull, @Nullable MoneyEstimate expectedFeatured,
        @Nullable MoneyEstimate worstCaseFeatured, List<RarityCost> byRarity) {

    /** @param expected the average cost of one item of this rarity, pity included */
    public record RarityCost(int rarity, MoneyEstimate expected) {}

    /**
     * @param disclosure the banner's odds disclosure, as stored
     * @param cost the ways to pay for a pull, preferred first
     * @return null if no way to pay has a money price
     */
    public static @Nullable BannerCosts of(JsonNode disclosure, List<BannerTypeDef.PullCost> cost, PriceBook prices) {
        BannerTypeDef.PullCost paid = cost.reversed().stream()
                .filter(option -> prices.estimate(option.currency(), option.amount()).isPresent()).findFirst().orElse(null);
        if (paid == null) {
            return null;
        }
        JsonNode featured = disclosure.path("featured");
        JsonNode worst = featured.path("worst_case");
        List<RarityCost> tiers = new ArrayList<>();
        for (JsonNode tier : disclosure.path("tiers").values()) {
            long ppm = tier.path("consolidated_ppm").asLong(0);
            if (ppm > 0) {
                tiers.add(new RarityCost(tier.get("rarity").asInt(),
                        price(prices, paid, new BigDecimal(1_000_000).divide(BigDecimal.valueOf(ppm), 9, RoundingMode.HALF_UP))));
            }
        }
        return new BannerCosts(paid.currency(), paid.amount(),
                featured.isObject() ? price(prices, paid, featured.get("expected_pulls").decimalValue()) : null,
                worst.isNumber() ? price(prices, paid, BigDecimal.valueOf(worst.asLong())) : null, List.copyOf(tiers));
    }

    private static MoneyEstimate price(PriceBook prices, BannerTypeDef.PullCost cost, BigDecimal pulls) {
        return prices.estimate(cost.currency(), pulls.multiply(BigDecimal.valueOf(cost.amount()))).orElseThrow();
    }
}
