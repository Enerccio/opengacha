package org.opengacha.config;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.config.yaml.Location;

/**
 * The products sold for real money in the platform stores, and the currency each one grants
 * (design §12). One versioned list: a change needs a new version, and the highest version is in
 * force. A product that is no longer listed can't be shown for sale, but a late receipt for it is
 * still credited as the last version that had it says.
 */
public record StoreProductsDef(int version, List<Product> products, Location location) {

    /** The stores a product can be sold in. */
    public enum Store { APPLE, GOOGLE, WEB }

    public StoreProductsDef {
        products = List.copyOf(products);
    }

    /**
     * One product.
     *
     * @param storeIds the product's ID in each store that sells it
     * @param grants what one purchase gives: exactly one paid currency, and optional free bonuses
     */
    public record Product(String id, Map<Store, String> storeIds, List<Grant> grants, Location location) {

        public Product {
            storeIds = Map.copyOf(storeIds);
            grants = List.copyOf(grants);
        }

        String canonical() {
            String stores = new TreeMap<>(storeIds).entrySet().stream()
                    .map(e -> "\"" + e.getKey() + "\":\"" + e.getValue() + "\"")
                    .collect(Collectors.joining(",", "{", "}"));
            String given = grants.stream()
                    .sorted(Comparator.comparing((Grant g) -> g.currency().value()).thenComparing(Grant::paid))
                    .map(g -> "[\"" + g.currency() + "\"," + g.paid() + "," + g.amount() + "]")
                    .collect(Collectors.joining(",", "[", "]"));
            return "{\"id\":\"" + id + "\",\"stores\":" + stores + ",\"grants\":" + given + "}";
        }
    }

    /** @param paid true for currency the player pays for, false for a free bonus */
    public record Grant(CurrencyId currency, boolean paid, long amount) {}

    /** The canonical form: what the content hash covers. */
    public String canonical() {
        return products.stream().sorted(Comparator.comparing(Product::id)).map(Product::canonical)
                .collect(Collectors.joining(",", "[", "]"));
    }

    public String contentHash() {
        return ContentHash.sha256(canonical());
    }
}
