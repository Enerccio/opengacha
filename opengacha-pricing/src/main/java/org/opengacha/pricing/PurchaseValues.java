package org.opengacha.pricing;

import static org.opengacha.persistence.jooq.Tables.REFUND_EVENT;
import static org.opengacha.persistence.jooq.Tables.STORE_PRODUCT_GRANT;
import static org.opengacha.persistence.jooq.Tables.STORE_PURCHASE;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.opengacha.account.Account;
import org.opengacha.account.Accounts;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.value.Money;
import org.opengacha.config.PriceCatalogDef;
import org.opengacha.config.StoreProductsDef.Store;
import org.opengacha.persistence.jooq.tables.records.StorePurchaseRecord;

/**
 * What a player's store purchases were worth, for revenue and support; never shown to players.
 * Some stores don't report what was paid (Google): then the price comes from the price catalog in
 * force when it was bought, and is marked as derived.
 */
public final class PurchaseValues {

    private final Accounts accounts;
    private final CatalogDocuments documents;

    public PurchaseValues(Accounts accounts, CatalogDocuments documents) {
        this.accounts = accounts;
        this.documents = documents;
    }

    /** @param derived true if the store did not report the price */
    public record Value(Money total, boolean derived) {}

    /** The value of each purchase that has one: reported by the store, or in the price catalog. */
    public Map<UUID, Value> values(DSLContext dsl, PlayerId player) {
        Map<UUID, Value> values = new LinkedHashMap<>();
        Account account = accounts.find(dsl, player).orElseThrow();
        for (StorePurchaseRecord row : dsl.selectFrom(STORE_PURCHASE).where(STORE_PURCHASE.PLAYER_ID.eq(player.value()))
                .orderBy(STORE_PURCHASE.CREDITED_AT).fetch()) {
            value(dsl, account, row).ifPresent(value -> values.put(row.getPurchaseId(), value));
        }
        return values;
    }

    /**
     * What the player really paid per unit, on average, for one paid currency in one real currency
     * ({@code weighted_actual}, design §13.2). Refunded and sandbox purchases don't count.
     *
     * @param perUnit in minor units
     */
    public record Average(CurrencyId currency, String moneyCurrency, BigDecimal perUnit, long units, boolean derived) {}

    public List<Average> averages(DSLContext dsl, PlayerId player) {
        record Key(String currency, String money) {}
        record Sum(long minor, long units, boolean derived) {}
        Map<Key, Sum> sums = new LinkedHashMap<>();
        Account account = accounts.find(dsl, player).orElseThrow();
        for (StorePurchaseRecord row : dsl.selectFrom(STORE_PURCHASE)
                .where(STORE_PURCHASE.PLAYER_ID.eq(player.value()), STORE_PURCHASE.SANDBOX.isFalse(),
                        DSL.notExists(DSL.selectOne().from(REFUND_EVENT)
                                .where(REFUND_EVENT.PURCHASE_ID.eq(STORE_PURCHASE.PURCHASE_ID), REFUND_EVENT.OUTCOME.eq("REVERSED"))))
                .orderBy(STORE_PURCHASE.CREDITED_AT).fetch()) {
            Value value = value(dsl, account, row).orElse(null);
            if (value == null) {
                continue;
            }
            var grant = dsl.selectFrom(STORE_PRODUCT_GRANT)
                    .where(STORE_PRODUCT_GRANT.VERSION.eq(row.getProductsVersion()), STORE_PRODUCT_GRANT.PRODUCT_ID.eq(row.getProductId()),
                            STORE_PRODUCT_GRANT.KIND.eq("PAID"))
                    .fetchSingle();
            sums.merge(new Key(grant.getCurrencyId(), value.total().currency().getCurrencyCode()),
                    new Sum(value.total().minorUnits(), Math.multiplyExact(grant.getAmount(), (long) row.getQuantity()), value.derived()),
                    (a, b) -> new Sum(Math.addExact(a.minor(), b.minor()), Math.addExact(a.units(), b.units()), a.derived() || b.derived()));
        }
        List<Average> averages = new ArrayList<>();
        sums.forEach((key, sum) -> averages.add(new Average(new CurrencyId(key.currency()), key.money(),
                BigDecimal.valueOf(sum.minor()).divide(BigDecimal.valueOf(sum.units()), 4, RoundingMode.HALF_UP), sum.units(), sum.derived())));
        return averages;
    }

    private Optional<Value> value(DSLContext dsl, Account account, StorePurchaseRecord row) {
        if (row.getPriceMinor() != null) {
            return Optional.of(new Value(Money.of(row.getPriceMinor(), row.getPriceCurrency()), false));
        }
        PriceCatalogDef catalog = documents.prices(dsl, row.getPurchasedAt().toInstant()).orElse(null);
        if (catalog == null) {
            return Optional.empty();
        }
        Map<String, Long> prices = catalog.packs().stream().filter(pack -> pack.product().equals(row.getProductId())).findFirst()
                .map(pack -> pack.prices().get(Store.valueOf(row.getPlatform()))).orElse(null);
        if (prices == null) {
            return Optional.empty();
        }
        String currency = PlayerPolicies.currencyOf(account.storeCountry()).filter(prices::containsKey)
                .or(() -> PlayerPolicies.currencyOf(account.jurisdiction()).filter(prices::containsKey))
                .orElse(catalog.defaultCurrency());
        Long price = prices.get(currency);
        return price == null ? Optional.empty() : Optional.of(new Value(Money.of(price, currency).times(row.getQuantity()), true));
    }
}
