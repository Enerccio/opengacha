package org.opengacha.designer.ui;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.opengacha.designer.workspace.Definition;
import org.opengacha.designer.workspace.Snapshot;
import org.opengacha.designer.yaml.YamlPath;

/**
 * What is known about a place in the configuration: whether it is a rate, what it may refer to,
 * and which keys it can have. Only help for typing: the loader decides what is valid, and what
 * isn't listed here can be edited all the same.
 */
final class Hints {

    private static final List<String> YES_NO = List.of("true", "false");

    private Hints() {}

    /** The nearest key above a place, list positions skipped. */
    private static String key(YamlPath path, int up) {
        List<Object> steps = path.steps();
        for (int i = steps.size() - 1; i >= 0; i--) {
            if (steps.get(i) instanceof String key && up-- == 0) {
                return key;
            }
        }
        return "";
    }

    static boolean isRate(YamlPath path) {
        String key = key(path, 0);
        return switch (key) {
            case "base" -> path.toString().contains("tiers[");
            case "step", "featured_share", "share" -> true;
            default -> key(path, 1).equals("rates") && path.toString().contains("curve");
        };
    }

    /** What to offer for a value or for a list's items; empty if anything goes. */
    static List<String> options(YamlPath path, Snapshot snapshot) {
        String key = key(path, 0);
        String parent = key(path, 1);
        return switch (key) {
            case "category", "categories" -> ids(snapshot, "categories");
            case "item", "featured" -> ids(snapshot, "items");
            case "items" -> parent.equals("pools") || key(path, 2).equals("pools") ? ids(snapshot, "items") : List.of();
            case "pool" -> parent.equals("scope") ? ids(snapshot, "pity_pools") : ids(snapshot, "pools");
            case "ref" -> parent.equals("acquisition") ? ids(snapshot, "acquisition_rules") : ids(snapshot, "pools");
            case "pity_pool" -> ids(snapshot, "pity_pools");
            case "banner_type" -> ids(snapshot, "banner_types");
            case "banner", "while_banner_live" -> ids(snapshot, "banner");
            case "currency", "to" -> parent.equals("available") || parent.equals("valid") ? List.of() : ids(snapshot, "currencies");
            case "id" -> switch (parent) {
                case "rate_table", "table" -> path.steps().size() > 2 ? ids(snapshot, "rate_table") : List.of();
                case "reward_rules" -> path.steps().size() > 2 && path.steps().getFirst().equals("rate_table")
                        ? ids(snapshot, "reward_rules") : List.of();
                default -> List.of();
            };
            case "counter", "counters", "resets" -> collect(snapshot, "pity_pools", "counters");
            case "tags", "item_tags", "banner_tags" -> tags(snapshot);
            case "any_of", "all_of" -> parent.equals("funded_by") ? funding(snapshot) : List.of();
            case "allowed" -> {
                List<String> all = new ArrayList<>(ids(snapshot, "currencies"));
                all.add("item:*");
                yield all;
            }
            case "kind" -> List.of("premium", "standard", "token");
            case "type" -> switch (parent) {
                case "scope" -> List.of("global", "tag", "pool", "banner");
                case "curve" -> List.of("none", "linear", "table");
                case "promo_campaign" -> List.of("shared", "unique");
                default -> List.of();
            };
            case "strategy" -> List.of("uniform", "rate_up", "targeted", "split");
            case "action" -> List.of("convert", "discard", "expire", "keep");
            case "match" -> List.of("all", "first");
            case "reset" -> List.of("never", "daily", "weekly", "monthly");
            case "long_run_rates" -> List.of("exact", "simulated");
            case "spend_order" -> List.of("free_expiring", "free", "paid");
            case "show_money_estimate" -> List.of("required", "optional", "off");
            case "money_estimate_method" -> List.of("no_discount", "smallest_pack");
            case "paid_currency", "paid_random_rewards" -> List.of("allowed", "disabled_unless_guardian_consent", "disabled");
            case "unknown_age" -> List.of("adult", "minor");
            case "on_abandon" -> List.of("auto_collect", "mail");
            case "account_classes" -> List.of("PLAYER", "TESTER", "STREAMER", "STAFF");
            case "platforms" -> List.of("APPLE", "GOOGLE", "WEB");
            case "exclude_featured", "prioritized", "enabled", "convert", "promotional", "player_claim", "opt_out_paid_random_rewards" -> YES_NO;
            default -> List.of();
        };
    }

    /** The keys a mapping can have, each with a value to start from. */
    static Map<String, Object> keys(YamlPath path, Snapshot snapshot) {
        List<Object> steps = path.steps();
        String key = key(path, 0);
        String parent = key(path, 1);
        String currency = first(ids(snapshot, "currencies"), "premium");
        String pool = first(ids(snapshot, "pools"), "pool");
        String item = first(ids(snapshot, "items"), "item");
        Map<String, Object> amount = map("currency", currency, "amount", "1");
        Map<String, Object> guarantee = map("counter", first(options(path.then("counter"), snapshot), "counter"), "after_losses", "1");
        boolean inList = steps.getLast() instanceof Integer;
        String place = inList ? key + "[]" : key;
        return switch (place) {
            case "rate_table" -> steps.size() == 1 ? map("weight_scale", "1_000_000", "long_run_rates", "exact",
                    "reward_rules", map("id", first(ids(snapshot, "reward_rules"), "rules"), "version", "1")) : map("id", "", "version", "1");
            case "tiers[]" -> map("pity", map("counter", guarantee.get("counter"), "hard", "90"), "resets", List.of());
            case "pity" -> map("hard", "90", "curve", map("type", "linear", "start", "74", "step", "60_000"));
            case "curve" -> map("start", "74", "step", "60_000", "rates", map("74", "66_000"));
            case "distribution", "inner", "then" -> distribution(guarantee, pool);
            case "off_rate" -> map("ref", pool, "exclude_featured", "true", "pools", List.of(map("pool", pool, "weight", "1")));
            case "branches[]" -> map("guarantee", guarantee, "categories", List.of());
            case "featured[]", "items[]" -> map("weight", "1");
            case "pools[]" -> map("pool", pool, "weight", "1");
            case "guarantee" -> guarantee;
            case "points" -> map("counter", guarantee.get("counter"), "to_guarantee", "1");
            case "pool", "acquisition" -> map("ref", pool);
            case "price", "cost[]" -> amount;
            case "grant" -> map("currency", currency, "amount", "1", "item", item, "count", "1");
            case "funded_by" -> map("any_of", List.of(), "all_of", List.of());
            case "base" -> map("tags", List.of());
            case "schedule" -> map("start", "2027-01-01T00:00:00Z", "end", "2027-02-01T00:00:00Z", "start_local", "2027-01-01T00:00",
                    "end_local", "2027-02-01T00:00");
            case "banner" -> map("overlays", map());
            case "groups[]" -> map("id", "group", "match", "first", "rules", List.of());
            case "rules[]" -> map("when", map("rarity", "5"), "grant", amount, "roll", map("table", map("id", "", "version", "1")));
            case "when", "not" -> map("rarity", "5", "featured", "true", "category", "", "tags", List.of(), "funded_by",
                    map("any_of", List.of()), "not", map());
            case "reward_rules" -> steps.size() == 1 ? map("max_roll_depth", "3") : map("id", "", "version", "1");
            case "offers[]" -> map("item", item, "count", "1", "items_from", map("banner", first(ids(snapshot, "banner"), "banner")),
                    "grant", amount, "limit", map("per_player", "1"), "available", map());
            case "limit" -> map("per_player", "1", "reset", "monthly");
            case "available", "valid" -> map("from", "2027-01-01T00:00:00Z", "to", "2027-02-01T00:00:00Z", "while_banner_live",
                    first(ids(snapshot, "banner"), "banner"));
            case "items_from" -> map("rarity", "5");
            case "on_overflow", "on_scope_end" -> map("to", currency, "ratio", "1:10");
            case "overlays" -> map("europe", map("enabled", "true"));
            case "by_rarity" -> map("5", map("max_copies", "7"));
            case "minors" -> map("paid_currency", "allowed", "paid_random_rewards", "allowed", "unknown_age", "adult");
            default -> switch (parent) {
                case "distribution" -> distribution(guarantee, pool);
                case "categories" -> map("acquisition", map("ref", first(ids(snapshot, "acquisition_rules"), "rules")));
                case "items" -> map("tags", List.of());
                case "pity_pools" -> map("tags", List.of(), "counters", List.of());
                case "banner_types" -> map("tags", List.of(), "cost", List.of(amount), "pull_counts", List.of("1", "10"));
                case "currencies" -> map("scope", map("type", "pool", "pool", first(ids(snapshot, "pity_pools"), "pool")), "cap", "300",
                        "on_overflow", map("action", "discard"), "on_scope_end", map("action", "discard"), "spend_order",
                        List.of("free_expiring", "free", "paid"));
                case "acquisition_rules" -> map("by_rarity", map(), "overrides", map());
                case "by_rarity", "overrides" -> map("max_copies", "7", "on_duplicate", map("grant", amount), "on_maxed", map("grant", amount));
                case "overlays" -> map("enabled", "false", "schedule", map(), "rate_table", map("id", "", "version", "1"));
                case "grant_sources" -> map("allowed", List.of(), "max_per_grant", map(currency, "1000"), "max_per_player_per_day",
                        map(currency, "1000"), "approval_above", map(currency, "1000"), "requires", List.of("reason"));
                case "policies" -> map("countries", List.of(), "show_money_estimate", "required", "money_estimate_method", "no_discount",
                        "minors", map("paid_random_rewards", "disabled"), "opt_out_paid_random_rewards", "true");
                default -> map();
            };
        };
    }

    private static Map<String, Object> distribution(Map<String, Object> guarantee, String pool) {
        return map("guarantee", guarantee, "pool", map("ref", pool), "off_rate", map("ref", pool), "prioritized", "true");
    }

    /** What a new definition starts with; the problem list says what it still needs. */
    static Object template(String section, String id, Snapshot snapshot) {
        String currency = first(ids(snapshot, "currencies"), "premium");
        String pool = first(ids(snapshot, "pools"), "pool");
        String pityPool = first(ids(snapshot, "pity_pools"), "pool");
        return switch (section) {
            case "items" -> map("category", first(ids(snapshot, "categories"), "category"), "rarity", "3");
            case "pools" -> map("items", List.of());
            case "pity_pools" -> map("tags", List.of(), "counters", List.of());
            case "banner_types" -> map("tags", List.of(), "pity_pool", pityPool, "cost", List.of(map("currency", currency, "amount", "160")),
                    "pull_counts", List.of("1", "10"));
            case "currencies" -> map("kind", "standard");
            case "acquisition_rules" -> map("version", "1", "by_rarity", map("5", map("max_copies", "7")));
            case "grant_sources" -> map("allowed", List.of(currency));
            case "rate_table" -> map("id", id, "version", "1", "pity_pool", pityPool,
                    "tiers", List.of(map("rarity", "5", "base", "6_000"), map("rarity", "3", "base", "remainder")),
                    "distribution", map("5", uniform(pool), "3", uniform(pool)));
            case "banner" -> map("id", id, "base", map("banner_type", first(ids(snapshot, "banner_types"), "type"),
                    "rate_table", map("id", first(ids(snapshot, "rate_table"), "table"), "version", "1"),
                    "schedule", map("start", "2027-01-01T00:00:00Z", "end", "2027-02-01T00:00:00Z")));
            case "shop" -> map("id", id, "version", "1", "offers", List.of(map("id", "offer", "item", first(ids(snapshot, "items"), "item"),
                    "price", map("currency", currency, "amount", "100"))));
            case "reward_rules" -> map("id", id, "version", "1", "groups", List.of(map("id", "group", "match", "first",
                    "rules", List.of(map("when", map("rarity", "5"), "grant", map("currency", currency, "amount", "1"))))));
            case "store_products" -> map("version", "1", "products", map());
            case "price_catalog" -> map("version", "1", "default_currency", "EUR", "packs", map());
            case "jurisdiction_policies" -> map("version", "1", "policies", map("DEFAULT", map("show_money_estimate", "optional")));
            case "drop_types" -> map("version", "1", "types", map());
            case "mail_campaign" -> map("id", id, "title", "Title", "body", "Text", "attachments",
                    List.of(map("currency", currency, "amount", "1")), "claim_window", map("until", "2027-02-01T00:00:00Z"));
            case "promo_campaign" -> map("id", id, "type", "shared", "code", "CODE", "reward",
                    List.of(map("currency", currency, "amount", "1")), "valid", map("to", "2027-02-01T00:00:00Z"));
            default -> map();
        };
    }

    /** A tier's distribution with another strategy, starting from the pool it had. */
    static Map<String, Object> strategy(String strategy, String rarity, String pool, Snapshot snapshot) {
        String item = snapshot.definitions("items").stream()
                .filter(found -> snapshot.value(found.file(), found.path().then("rarity")).filter(rarity::equals).isPresent())
                .map(Definition::id).findFirst().orElseGet(() -> first(ids(snapshot, "items"), "item"));
        String counter = first(collect(snapshot, "pity_pools", "counters"), "counter");
        Map<String, Object> rateUp = map("strategy", "rate_up", "featured_share", "500_000", "featured", List.of(item), "off_rate",
                map("ref", pool));
        return switch (strategy) {
            case "rate_up" -> rateUp;
            case "targeted" -> map("strategy", "targeted", "points", map("counter", counter, "to_guarantee", "1"), "inner", rateUp);
            case "split" -> map("strategy", "split", "branches", List.of(map("id", "a", "share", "500_000", "then", uniform(pool)),
                    map("id", "b", "share", "500_000", "then", uniform(pool))));
            default -> uniform(pool);
        };
    }

    static Map<String, Object> uniform(String pool) {
        return map("strategy", "uniform", "pool", map("ref", pool));
    }

    static Map<String, Object> map(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    static List<String> ids(Snapshot snapshot, String section) {
        return snapshot.definitions(section).stream().map(Definition::id).distinct().sorted().toList();
    }

    static String first(List<String> options, String fallback) {
        return options.isEmpty() ? fallback : options.getFirst();
    }

    private static List<String> tags(Snapshot snapshot) {
        TreeSet<String> all = new TreeSet<>();
        for (String section : List.of("items", "pity_pools", "banner_types")) {
            all.addAll(collect(snapshot, section, "tags"));
        }
        return List.copyOf(all);
    }

    /** A pity pool's counters. */
    static List<String> counters(Snapshot snapshot, @Nullable String pityPool) {
        return snapshot.definitions("pity_pools").stream().filter(pool -> pool.id().equals(pityPool))
                .flatMap(pool -> strings(snapshot.value(pool.file(), pool.path().then("counters")).orElse(null)).stream()).toList();
    }

    private static List<String> collect(Snapshot snapshot, String section, String key) {
        TreeSet<String> all = new TreeSet<>();
        snapshot.definitions(section).forEach(definition ->
                all.addAll(strings(snapshot.value(definition.file(), definition.path().then(key)).orElse(null))));
        return List.copyOf(all);
    }

    static List<String> strings(@Nullable Object list) {
        return list instanceof Collection<?> items
                ? items.stream().filter(String.class::isInstance).map(String.class::cast).toList() : List.of();
    }

    private static List<String> funding(Snapshot snapshot) {
        List<String> sources = new ArrayList<>();
        for (Definition currency : snapshot.definitions("currencies")) {
            if (snapshot.value(currency.file(), currency.path().then("kind")).filter("premium"::equals).isPresent()) {
                sources.add(currency.id() + "_paid");
                sources.add(currency.id() + "_free");
            } else {
                sources.add(currency.id());
            }
        }
        return sources;
    }
}
