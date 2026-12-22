package org.opengacha.pricing;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.value.Money;
import org.opengacha.config.JurisdictionPoliciesDef.EstimateMethod;
import org.opengacha.config.PriceCatalogDef;
import org.opengacha.config.PriceCatalogDef.Pack;
import org.opengacha.config.ShopDef;
import org.opengacha.config.StoreProductsDef.Store;

/**
 * Unit prices in one real currency on one platform (design §13.2). A paid currency's unit price
 * comes from the packs that sell it. Another currency's comes from the shop offers that sell it,
 * followed back to a paid currency: if a ticket costs 160 gems, it is worth 160 gems. A currency
 * that can only be earned has none.
 *
 * <p>With several offers the highest price counts, as for packs: an estimate must not rely on a
 * discount. Unit prices are exact; only the final amount is rounded, half up.
 */
public final class PriceBook {

    private final PriceCatalogDef catalog;
    private final EstimateMethod method;
    private final String moneyCurrency;
    private final Map<CurrencyId, Fraction> units = new HashMap<>();

    /**
     * @param shops the shops in force; offers whose time window is not open now do not count
     * @param platform null for the highest price of all platforms
     */
    public PriceBook(PriceCatalogDef catalog, Collection<ShopDef> shops, EstimateMethod method, @Nullable Store platform,
            String moneyCurrency, Instant now) {
        this.catalog = catalog;
        this.method = method;
        this.moneyCurrency = moneyCurrency;
        for (Store store : platform == null ? List.of(Store.values()) : List.of(platform)) {
            catalog.packs().stream().map(Pack::currency).distinct().forEach(currency -> {
                Fraction unit = reference(currency, store);
                if (unit != null) {
                    units.merge(currency, unit, PriceBook::higher);
                }
            });
        }
        Map<CurrencyId, List<ShopDef.Offer>> sellers = new HashMap<>();
        for (ShopDef shop : shops) {
            for (ShopDef.Offer offer : shop.offers()) {
                ShopDef.Availability available = offer.available();
                if (offer.goods() instanceof ShopDef.Goods.Currency goods
                        && (available.from() == null || !now.isBefore(available.from()))
                        && (available.to() == null || now.isBefore(available.to()))) {
                    sellers.computeIfAbsent(goods.currency(), key -> new java.util.ArrayList<>()).add(offer);
                }
            }
        }
        sellers.keySet().stream().sorted(Comparator.comparing(CurrencyId::value))
                .forEach(currency -> resolve(currency, sellers, new HashSet<>()));
    }

    /** The reference price of one paid unit in one store: null if nothing at a normal price sells it there. */
    private @Nullable Fraction reference(CurrencyId currency, Store store) {
        Fraction best = null;
        long smallest = Long.MAX_VALUE;
        for (Pack pack : catalog.packs()) {
            Long price = pack.prices().getOrDefault(store, Map.of()).get(moneyCurrency);
            if (pack.promotional() || !pack.currency().equals(currency) || price == null) {
                continue;
            }
            Fraction unit = Fraction.of(price, pack.paid());
            switch (method) {
                case NO_DISCOUNT -> best = best == null ? unit : higher(best, unit);
                case SMALLEST_PACK -> {
                    if (pack.paid() <= smallest) {
                        best = pack.paid() < smallest || best == null ? unit : higher(best, unit);
                        smallest = pack.paid();
                    }
                }
            }
        }
        return best;
    }

    private @Nullable Fraction resolve(CurrencyId currency, Map<CurrencyId, List<ShopDef.Offer>> sellers, Set<CurrencyId> visiting) {
        Fraction known = units.get(currency);
        if (known != null || !visiting.add(currency)) { // import refuses circles; never loop even so
            return known;
        }
        Fraction best = null;
        for (ShopDef.Offer offer : sellers.getOrDefault(currency, List.of())) {
            Fraction unit = resolve(offer.price().currency(), sellers, visiting);
            if (unit != null) {
                Fraction via = unit.times(Fraction.of(offer.price().amount(), ((ShopDef.Goods.Currency) offer.goods()).amount()));
                best = best == null ? via : higher(best, via);
            }
        }
        visiting.remove(currency);
        if (best != null) {
            units.put(currency, best);
        }
        return best;
    }

    private static Fraction higher(Fraction a, Fraction b) {
        return a.compareTo(b) >= 0 ? a : b;
    }

    public String moneyCurrency() {
        return moneyCurrency;
    }

    /** What an amount of a currency is worth; empty if it cannot be bought. */
    public Optional<MoneyEstimate> estimate(CurrencyId currency, long amount) {
        return estimate(currency, BigDecimal.valueOf(amount));
    }

    /** As {@link #estimate(CurrencyId, long)}, for averages such as the expected cost of an item. */
    public Optional<MoneyEstimate> estimate(CurrencyId currency, BigDecimal amount) {
        Fraction unit = units.get(currency);
        return unit == null ? Optional.empty() : Optional.of(new MoneyEstimate(
                Money.of(unit.times(Fraction.of(amount)).rounded(), moneyCurrency), method, catalog.version()));
    }

    /** Whether a store (null: any store) has prices in a real currency. */
    static boolean sells(PriceCatalogDef catalog, @Nullable Store platform, String moneyCurrency) {
        return catalog.packs().stream().filter(pack -> !pack.promotional())
                .flatMap(pack -> pack.prices().entrySet().stream())
                .anyMatch(entry -> (platform == null || entry.getKey() == platform) && entry.getValue().containsKey(moneyCurrency));
    }
}
