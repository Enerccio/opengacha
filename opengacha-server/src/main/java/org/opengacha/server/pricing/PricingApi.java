package org.opengacha.server.pricing;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.pricing.BannerCosts;
import org.opengacha.pricing.MoneyEstimate;
import org.opengacha.pricing.PlayerTerms;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** JSON shapes shared by every response that carries a price. */
public final class PricingApi {

    private PricingApi() {}

    /** An in-game price, with what it is worth in money if the player's policy shows that. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Price(String currency, long amount, @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Estimate moneyEstimate) {

        public static Price of(CurrencyId currency, long amount, PlayerTerms terms) {
            return new Price(currency.value(), amount, Estimate.of(terms.shown(currency, amount)));
        }

        public static Price of(CurrencyId currency, long amount, @Nullable MoneyEstimate estimate) {
            return new Price(currency.value(), amount, Estimate.of(estimate));
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Estimate(long amountMinor, String currency, boolean approximate, String method, int priceCatalogVersion) {

        public static @Nullable Estimate of(@Nullable MoneyEstimate estimate) {
            return estimate == null ? null : new Estimate(estimate.money().minorUnits(), estimate.money().currency().getCurrencyCode(),
                    true, lower(estimate.method()), estimate.priceCatalogVersion());
        }
    }

    /** What the odds mean in money: averages, and the worst case if something guarantees the featured item. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Costs(Price perPull, @Nullable Estimate expectedFeatured, @Nullable Estimate worstCaseFeatured, List<RarityCost> byRarity) {

        public static Costs of(BannerCosts costs, PlayerTerms terms) {
            return new Costs(Price.of(costs.currency(), costs.perPull(), terms), Estimate.of(costs.expectedFeatured()),
                    Estimate.of(costs.worstCaseFeatured()),
                    costs.byRarity().stream().map(tier -> new RarityCost(tier.rarity(), Estimate.of(tier.expected()))).toList());
        }
    }

    public record RarityCost(int rarity, @Nullable Estimate expected) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record PolicyResponse(String policy, @Nullable String country, @Nullable Integer version, String showMoneyEstimate,
            boolean treatedAsMinor, boolean canBuyPaidCurrency, boolean paidRandomRewards, boolean optedOut, boolean canOptOut) {

        static PolicyResponse of(PlayerTerms terms) {
            return new PolicyResponse(terms.policy().id(), terms.country(), terms.policiesVersion(), lower(terms.policy().moneyEstimate()),
                    terms.minor(), terms.paidCurrency(), terms.paidRandomRewards(), terms.optedOut(), terms.policy().optOut());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record PolicyRequest(@Nullable Boolean paidRandomRewards) {}

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
