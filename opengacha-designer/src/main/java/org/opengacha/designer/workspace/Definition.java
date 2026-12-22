package org.opengacha.designer.workspace;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.designer.yaml.YamlPath;

/**
 * One thing defined in the bundle, such as a banner or an item, and where.
 *
 * @param section the top-level key it is under
 * @param version null in sections without versions of their own
 */
public record Definition(String section, String id, @Nullable String version, String file, YamlPath path) {

    /** Sections holding many definitions by ID; every other section is one definition. */
    public static final Set<String> BY_ID = Set.of("categories", "items", "pools", "pity_pools", "banner_types", "currencies",
            "acquisition_rules", "grant_sources");

    /** Every section, in the order the designer lists them. */
    public static final List<String> SECTIONS = List.of("rate_table", "banner", "banner_types", "pity_pools", "items", "categories",
            "pools", "reward_rules", "currencies", "acquisition_rules", "shop", "grant_sources", "store_products", "price_catalog",
            "jurisdiction_policies", "drop_types", "mail_campaign", "promo_campaign");

    static Definition of(String section, String file, YamlPath path, @Nullable Object value) {
        return value instanceof Map<?, ?> map
                ? new Definition(section, text(map.get("id"), section), map.get("version") == null ? null : text(map.get("version"), ""),
                        file, path)
                : new Definition(section, section, null, file, path);
    }

    private static String text(@Nullable Object value, String fallback) {
        return value instanceof String string ? string : fallback;
    }

    /** As it is referred to: {@code id} or {@code id vN}. */
    public String name() {
        return version == null ? id : id + " v" + version;
    }
}
