package org.opengacha.config;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.config.StoreProductsDef.Store;
import org.opengacha.config.yaml.Location;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the store products cost in real money, per platform and price currency, taxes included
 * (design §13.2). Money estimates are computed from it. It holds a copy of what each pack grants,
 * so a version means the same forever, whatever the product list says later.
 *
 * @param defaultCurrency ISO 4217 code used for players whose own price currency is unknown or has no
 *     prices
 * @param leftoverWarningPercent the leftover report flags a price if a player starting with nothing is
 *     left with more than this share of it
 */
public record PriceCatalogDef(int version, String defaultCurrency, int leftoverWarningPercent, List<Pack> packs, Location location)
        implements VersionedDocument {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public PriceCatalogDef {
        packs = packs.stream().sorted(Comparator.comparing(Pack::product)).toList();
    }

    /**
     * One product's prices.
     *
     * @param currency the premium currency it sells
     * @param paid paid units one purchase grants
     * @param bonus free units of the same currency that come with it; they never lower the unit price
     * @param promotional a sale, a first-purchase double and the like: never the basis of an estimate
     * @param prices ISO 4217 code to minor units, per platform
     */
    public record Pack(String product, CurrencyId currency, long paid, long bonus, boolean promotional,
            Map<Store, Map<String, Long>> prices) {

        public Pack {
            Map<Store, Map<String, Long>> copy = new TreeMap<>();
            prices.forEach((store, byCurrency) -> copy.put(store, java.util.Collections.unmodifiableMap(new TreeMap<>(byCurrency))));
            prices = java.util.Collections.unmodifiableMap(copy);
        }
    }

    @Override
    public Kind kind() {
        return Kind.PRICE_CATALOG;
    }

    @Override
    public String canonical() {
        List<Object> list = new ArrayList<>();
        for (Pack pack : packs) {
            Map<String, Object> prices = new TreeMap<>();
            pack.prices().forEach((store, byCurrency) -> prices.put(store.name().toLowerCase(Locale.ROOT), byCurrency));
            list.add(new TreeMap<>(Map.of("product", pack.product(), "currency", pack.currency().value(), "paid", pack.paid(),
                    "bonus", pack.bonus(), "promotional", pack.promotional(), "prices", prices)));
        }
        return JSON.writeValueAsString(new TreeMap<>(Map.of("default_currency", defaultCurrency,
                "leftover_warning_percent", leftoverWarningPercent, "packs", list)));
    }

    /** Reads {@link #canonical()} back. */
    public static PriceCatalogDef parse(int version, String canonical) {
        JsonNode root = JSON.readTree(canonical);
        List<Pack> packs = new ArrayList<>();
        for (JsonNode pack : root.get("packs").values()) {
            Map<Store, Map<String, Long>> prices = new TreeMap<>();
            pack.get("prices").properties().forEach(store -> {
                Map<String, Long> byCurrency = new TreeMap<>();
                store.getValue().properties().forEach(price -> byCurrency.put(price.getKey(), price.getValue().asLong()));
                prices.put(Store.valueOf(store.getKey().toUpperCase(Locale.ROOT)), byCurrency);
            });
            packs.add(new Pack(pack.get("product").asString(), new CurrencyId(pack.get("currency").asString()),
                    pack.get("paid").asLong(), pack.get("bonus").asLong(), pack.get("promotional").asBoolean(), prices));
        }
        return new PriceCatalogDef(version, root.get("default_currency").asString(),
                root.get("leftover_warning_percent").asInt(), packs, Location.NONE);
    }
}
