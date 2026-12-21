package org.opengacha.config;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.PoolId;
import org.opengacha.engine.rules.Action;
import org.opengacha.engine.rules.Condition;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.rules.Rule;
import org.opengacha.engine.rules.RuleGroup;
import org.opengacha.engine.table.Branch;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.FeaturedItem;
import org.opengacha.engine.table.Guarantee;
import org.opengacha.engine.table.OffRate;
import org.opengacha.engine.table.PityCurve;
import org.opengacha.engine.table.PityRule;
import org.opengacha.engine.table.Pool;
import org.opengacha.engine.table.PoolEntry;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;
import org.opengacha.engine.table.WeightedPool;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * Writes a rate table as a self-contained snapshot: one YAML file with the table, its pinned
 * reward rules, every secondary table they roll, and the items, categories, pools and pity pools
 * all of them use. Loading the snapshot gives the same model and the same content hash, which is
 * how a published version is frozen without depending on catalog data that can change later.
 */
public final class ConfigWriter {

    private final LoadedConfig config;
    private final Map<VersionRef, Map<String, Object>> tables = new TreeMap<>(BY_REF);
    private final Map<VersionRef, Map<String, Object>> ruleSets = new TreeMap<>(BY_REF);
    private final Map<PoolId, Pool> pools = new TreeMap<>(Comparator.comparing(PoolId::value));
    private final Set<ItemId> items = new TreeSet<>(Comparator.comparing(ItemId::value));
    private final Set<CategoryId> categories = new TreeSet<>(Comparator.comparing(CategoryId::value));
    private final Set<PityPoolId> pityPools = new TreeSet<>(Comparator.comparing(PityPoolId::value));

    private static final Comparator<VersionRef> BY_REF =
            Comparator.comparing(VersionRef::id).thenComparingInt(VersionRef::version);

    private ConfigWriter(LoadedConfig config) {
        this.config = config;
    }

    /** The snapshot of {@code table}; {@code config} supplies item, category and pity pool definitions. */
    public static String snapshot(ConfiguredTable table, LoadedConfig config) {
        ConfigWriter writer = new ConfigWriter(config);
        writer.table(table.table(), table.rules());
        if (table.longRunRates() != LongRunRates.EXACT) {
            writer.tables.get(table.ref()).put("long_run_rates", table.longRunRates().yaml());
        }
        return writer.write();
    }

    private String write() {
        for (Pool pool : pools.values()) {
            pool.entries().forEach(entry -> items.add(entry.item()));
        }
        for (ItemId item : items) {
            categories.add(item(item).category());
        }
        Map<String, Object> catalog = new LinkedHashMap<>();
        Map<String, Object> categoryMap = new LinkedHashMap<>();
        for (CategoryId id : categories) {
            CategoryDef def = config.categories().get(id);
            Map<String, Object> body = new LinkedHashMap<>();
            if (def != null && def.acquisition() != null) {
                body.put("acquisition", Map.of("ref", def.acquisition()));
            }
            categoryMap.put(id.value(), body);
        }
        catalog.put("categories", categoryMap);
        Map<String, Object> itemMap = new LinkedHashMap<>();
        for (ItemId id : items) {
            ItemDef def = item(id);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("category", def.category().value());
            body.put("rarity", def.rarity());
            if (!def.tags().isEmpty()) {
                body.put("tags", def.tags().stream().map(Object::toString).sorted().toList());
            }
            itemMap.put(id.value(), body);
        }
        catalog.put("items", itemMap);
        Map<String, Object> poolMap = new LinkedHashMap<>();
        for (Pool pool : pools.values()) {
            List<Object> entries = new ArrayList<>();
            for (PoolEntry entry : pool.entries()) {
                entries.add(entry.weight() == 1 ? entry.item().value() : weighted("item", entry.item().value(), entry.weight()));
            }
            poolMap.put(pool.id().value(), Map.of("items", entries));
        }
        catalog.put("pools", poolMap);
        Map<String, Object> pityPoolMap = new LinkedHashMap<>();
        for (PityPoolId id : pityPools) {
            PityPoolDef def = config.pityPools().get(id);
            Map<String, Object> body = new LinkedHashMap<>();
            if (!def.tags().isEmpty()) {
                body.put("tags", def.tags().stream().map(Object::toString).sorted().toList());
            }
            body.put("counters", def.counters().stream().map(Object::toString).sorted().toList());
            pityPoolMap.put(id.value(), body);
        }
        catalog.put("pity_pools", pityPoolMap);

        List<Object> documents = new ArrayList<>();
        documents.add(catalog);
        ruleSets.values().forEach(body -> documents.add(Map.of("reward_rules", body)));
        tables.values().forEach(body -> documents.add(Map.of("rate_table", body)));

        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setIndent(2);
        options.setWidth(120);
        options.setExplicitStart(false);
        return new Yaml(options).dumpAll(documents.iterator());
    }

    private ItemDef item(ItemId id) {
        ItemDef def = config.items().get(id);
        if (def == null) {
            throw new IllegalArgumentException("Item " + id + " is not defined in the configuration");
        }
        return def;
    }

    // ---------------------------------------------------------------- tables

    private void table(RateTable table, @Nullable RewardRuleSet rules) {
        VersionRef ref = new VersionRef(table.id().value(), table.version());
        if (tables.containsKey(ref)) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        tables.put(ref, body);
        pityPools.add(table.pityPool());
        body.put("id", table.id().value());
        body.put("version", table.version());
        body.put("pity_pool", table.pityPool().value());
        List<Object> tiers = new ArrayList<>();
        Map<Object, Object> distributions = new LinkedHashMap<>();
        for (Tier tier : table.tiers()) {
            Map<String, Object> tierBody = new LinkedHashMap<>();
            tierBody.put("rarity", tier.rarity());
            tierBody.put("base", tier.base() instanceof TierBase.Fixed fixed ? (Object) fixed.rate().value() : "remainder");
            if (tier.pity() != null) {
                tierBody.put("pity", pity(tier.pity()));
            }
            if (!tier.resets().isEmpty()) {
                tierBody.put("resets", tier.resets().stream().map(Object::toString).sorted().toList());
            }
            tiers.add(tierBody);
            distributions.put(tier.rarity(), distribution(tier.distribution(), true));
        }
        body.put("tiers", tiers);
        body.put("distribution", distributions);
        if (rules != null) {
            body.put("reward_rules", ref(rules.id().value(), rules.version()));
            rules(rules);
        }
    }

    private static Map<String, Object> pity(PityRule pity) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("counter", pity.counter().value());
        if (pity.hard() != null) {
            body.put("hard", pity.hard());
        }
        switch (pity.curve()) {
            case PityCurve.None none -> {}
            case PityCurve.Linear linear -> body.put("curve",
                    map("type", "linear", "start", linear.start(), "step", linear.step().value()));
            case PityCurve.Table table -> {
                Map<Object, Object> rates = new LinkedHashMap<>();
                table.rates().forEach((pull, rate) -> rates.put(pull, rate.value()));
                body.put("curve", map("type", "table", "rates", rates));
            }
        }
        return body;
    }

    private Map<String, Object> distribution(Distribution distribution, boolean withStrategy) {
        Map<String, Object> body = new LinkedHashMap<>();
        switch (distribution) {
            case Distribution.Uniform uniform -> {
                body.put("strategy", "uniform");
                putPools(body, uniform.pools());
            }
            case Distribution.Split split -> {
                body.put("strategy", "split");
                if (split.prioritized()) {
                    body.put("prioritized", true);
                }
                List<Object> branches = new ArrayList<>();
                for (Branch branch : split.branches()) {
                    Map<String, Object> branchBody = new LinkedHashMap<>();
                    branchBody.put("id", branch.id().value());
                    branchBody.put("share", branch.share().value());
                    if (branch.guarantee() != null) {
                        branchBody.put("guarantee", guarantee(branch.guarantee()));
                    }
                    branchBody.put("then", distribution(branch.then(), true));
                    branches.add(branchBody);
                }
                body.put("branches", branches);
            }
            case Distribution.RateUp rateUp -> {
                if (withStrategy) {
                    body.put("strategy", "rate_up");
                }
                body.put("featured_share", rateUp.featuredShare().value());
                if (rateUp.guarantee() != null) {
                    body.put("guarantee", guarantee(rateUp.guarantee()));
                }
                List<Object> featured = new ArrayList<>();
                for (FeaturedItem item : rateUp.featured()) {
                    items.add(item.item());
                    featured.add(item.weight() == 1 ? item.item().value() : weighted("item", item.item().value(), item.weight()));
                }
                body.put("featured", featured);
                OffRate offRate = rateUp.offRate();
                if (offRate != null) {
                    if (offRate.excludeFeatured() && offRate.pools().size() == 1 && offRate.pools().getFirst().weight() == 1) {
                        Pool pool = offRate.pools().getFirst().pool();
                        pools.put(pool.id(), pool);
                        body.put("off_rate", Map.of("ref", pool.id().value()));
                    } else {
                        Map<String, Object> offRateBody = new LinkedHashMap<>();
                        offRateBody.put("exclude_featured", offRate.excludeFeatured());
                        offRateBody.put("pools", weightedPools(offRate.pools()));
                        body.put("off_rate", offRateBody);
                    }
                }
            }
            case Distribution.Targeted targeted -> {
                body.put("strategy", "targeted");
                body.put("points", map("counter", targeted.points().value(), "to_guarantee", targeted.pointsToGuarantee()));
                body.put("inner", distribution(targeted.inner(), false));
            }
        }
        return body;
    }

    private void putPools(Map<String, Object> body, List<WeightedPool> weighted) {
        if (weighted.size() == 1 && weighted.getFirst().weight() == 1) {
            Pool pool = weighted.getFirst().pool();
            pools.put(pool.id(), pool);
            body.put("pool", Map.of("ref", pool.id().value()));
        } else {
            body.put("pools", weightedPools(weighted));
        }
    }

    private List<Object> weightedPools(List<WeightedPool> weighted) {
        List<Object> list = new ArrayList<>();
        for (WeightedPool entry : weighted) {
            pools.put(entry.pool().id(), entry.pool());
            list.add(weighted("pool", entry.pool().id().value(), entry.weight()));
        }
        return list;
    }

    private static Map<String, Object> guarantee(Guarantee guarantee) {
        return map("counter", guarantee.counter().value(), "after_losses", guarantee.afterLosses());
    }

    // ---------------------------------------------------------------- rules

    private void rules(RewardRuleSet rules) {
        VersionRef ref = new VersionRef(rules.id().value(), rules.version());
        if (ruleSets.containsKey(ref)) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        ruleSets.put(ref, body);
        body.put("id", rules.id().value());
        body.put("version", rules.version());
        body.put("max_roll_depth", rules.maxRollDepth());
        List<Object> groups = new ArrayList<>();
        for (RuleGroup group : rules.groups()) {
            List<Object> ruleList = new ArrayList<>();
            for (Rule rule : group.rules()) {
                ruleList.add(rule(rule));
            }
            groups.add(map("id", group.id(), "match", group.match() == RuleGroup.Match.ALL ? "all" : "first", "rules", ruleList));
        }
        body.put("groups", groups);
    }

    private Map<String, Object> rule(Rule rule) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (!(rule.when() instanceof Condition.All all && all.conditions().isEmpty())) {
            body.put("when", condition(rule.when()));
        }
        List<Object> grants = new ArrayList<>();
        for (Action action : rule.actions()) {
            switch (action) {
                case Action.GrantCurrency grant -> grants.add(map("currency", grant.currency().value(), "amount", grant.amount().value()));
                case Action.GrantItem grant -> {
                    items.add(grant.item());
                    grants.add(map("item", grant.item().value(), "count", grant.count()));
                }
                case Action.Roll roll -> {
                    if (body.containsKey("roll")) {
                        throw new IllegalArgumentException("A rule with two roll actions cannot be written");
                    }
                    table(roll.table(), roll.rules());
                    body.put("roll", Map.of("table", ref(roll.table().id().value(), roll.table().version())));
                }
            }
        }
        if (!grants.isEmpty()) {
            body.put("grant", grants);
        }
        return body;
    }

    private Map<String, Object> condition(Condition condition) {
        return switch (condition) {
            case Condition.BannerTag c -> Map.of("banner_tag", c.tag().value());
            case Condition.Category c -> {
                categories.add(c.category());
                yield Map.of("category", c.category().value());
            }
            case Condition.Rarity c -> {
                if (c.min() == c.max()) {
                    yield Map.of("rarity", c.min());
                }
                Map<String, Object> range = new LinkedHashMap<>();
                range.put("min", c.min());
                if (c.max() != Integer.MAX_VALUE) {
                    range.put("max", c.max());
                }
                yield Map.of("rarity", range);
            }
            case Condition.Item c -> {
                items.add(c.item());
                yield Map.of("item", c.item().value());
            }
            case Condition.ItemTag c -> Map.of("item_tag", c.tag().value());
            case Condition.Featured c -> Map.of("featured", true);
            case Condition.GuaranteeUsed c -> Map.of("guarantee_used", true);
            case Condition.PityTriggered c -> Map.of("pity_triggered",
                    c.triggers().stream().map(t -> t.name().toLowerCase()).sorted().toList());
            case Condition.FundedBy c -> Map.of("funded_by", Map.of(
                    c.match() == Condition.FundedBy.Match.ANY_OF ? "any_of" : "all_of",
                    c.sources().stream().map(Object::toString).sorted().toList()));
            case Condition.All c -> Map.of("all", c.conditions().stream().map(this::condition).toList());
            case Condition.Any c -> Map.of("any", c.conditions().stream().map(this::condition).toList());
            case Condition.Not c -> Map.of("not", condition(c.condition()));
        };
    }

    // ---------------------------------------------------------------- helpers

    private static Map<String, Object> ref(String id, int version) {
        return map("id", id, "version", version);
    }

    private static Map<String, Object> weighted(String key, String id, int weight) {
        return map(key, id, "weight", weight);
    }

    private static Map<String, Object> map(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }
}
