package org.opengacha.pricing;

import static org.opengacha.persistence.jooq.Tables.BANNER_TYPE_COST;
import static org.opengacha.persistence.jooq.Tables.BANNER_TYPE_PRICING;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeSet;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.catalog.ShopVersions;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.config.JurisdictionPoliciesDef.EstimateMethod;
import org.opengacha.config.PriceCatalogDef;
import org.opengacha.config.ShopDef;
import org.opengacha.config.StoreProductsDef.Store;

/**
 * Every price in the game in every real currency on every platform, for admins: whatever players
 * are shown (design §13.4). Works for any price catalog version, so a draft can be looked at
 * before it is approved.
 */
public final class PriceReport {

    private final Clock clock;
    private final ShopVersions shops;

    public PriceReport(Clock clock, ShopVersions shops) {
        this.clock = clock;
        this.shops = shops;
    }

    /**
     * One price on one platform in one real currency.
     *
     * @param what a pull count of a banner type, or a shop offer
     * @param leftover the least of the price's currency a player who buys packs for it is left with;
     *     null if packs don't sell that currency
     * @param flagged whether that is more than the catalog's warning share of the price
     */
    public record Line(String what, CurrencyId currency, long amount, Store platform, MoneyEstimate estimate, @Nullable Long leftover,
            boolean flagged) {}

    private record Price(String what, CurrencyId currency, long amount) {}

    public List<Line> lines(DSLContext dsl, PriceCatalogDef catalog, EstimateMethod method) {
        List<ShopDef> inForce = shops.inForce(dsl);
        List<Price> prices = prices(dsl, inForce);
        List<Line> lines = new ArrayList<>();
        for (Store platform : Store.values()) {
            TreeSet<String> currencies = new TreeSet<>();
            catalog.packs().forEach(pack -> currencies.addAll(pack.prices().getOrDefault(platform, Map.of()).keySet()));
            for (String moneyCurrency : currencies) {
                PriceBook book = new PriceBook(catalog, inForce, method, platform, moneyCurrency, clock.instant());
                for (Price price : prices) {
                    MoneyEstimate estimate = book.estimate(price.currency(), price.amount()).orElse(null);
                    if (estimate == null) {
                        continue;
                    }
                    List<Long> packs = catalog.packs().stream()
                            .filter(pack -> !pack.promotional() && pack.currency().equals(price.currency())
                                    && pack.prices().getOrDefault(platform, Map.of()).containsKey(moneyCurrency))
                            .map(pack -> pack.paid() + pack.bonus()).toList();
                    OptionalLong least = Leftovers.least(packs, price.amount());
                    Long leftover = least.isPresent() ? least.getAsLong() : null;
                    lines.add(new Line(price.what(), price.currency(), price.amount(), platform, estimate, leftover,
                            leftover != null && leftover * 100.0 > (double) price.amount() * catalog.leftoverWarningPercent()));
                }
            }
        }
        return lines;
    }

    private static List<Price> prices(DSLContext dsl, List<ShopDef> shops) {
        List<Price> prices = new ArrayList<>();
        dsl.selectFrom(BANNER_TYPE_PRICING).orderBy(BANNER_TYPE_PRICING.BANNER_TYPE_ID).forEach(pricing ->
                dsl.selectFrom(BANNER_TYPE_COST)
                        .where(BANNER_TYPE_COST.BANNER_TYPE_ID.eq(pricing.getBannerTypeId()))
                        .orderBy(BANNER_TYPE_COST.POSITION)
                        .forEach(cost -> {
                            for (Integer count : pricing.getPullCounts()) {
                                prices.add(new Price(pricing.getBannerTypeId() + ": " + count + (count == 1 ? " pull" : " pulls"),
                                        new CurrencyId(cost.getCurrencyId()), Math.multiplyExact(cost.getAmount(), (long) count)));
                            }
                        }));
        for (ShopDef shop : shops) {
            for (ShopDef.Offer offer : shop.offers()) {
                prices.add(new Price(shop.id() + ": " + offer.id(), offer.price().currency(), offer.price().amount()));
            }
        }
        return prices;
    }
}
