package org.opengacha.config;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.PoolId;
import org.opengacha.common.id.Tag;
import org.opengacha.engine.rules.ItemCatalog;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.table.Pool;

/** Everything a set of configuration files defined, resolved and validated. */
public record LoadedConfig(
        Map<CategoryId, CategoryDef> categories,
        Map<ItemId, ItemDef> items,
        Map<PoolId, Pool> pools,
        Map<PityPoolId, PityPoolDef> pityPools,
        Map<VersionRef, ConfiguredTable> rateTables,
        Map<VersionRef, RewardRuleSet> rewardRules) {

    public LoadedConfig {
        categories = Map.copyOf(categories);
        items = Map.copyOf(items);
        pools = Map.copyOf(pools);
        pityPools = Map.copyOf(pityPools);
        rateTables = Map.copyOf(rateTables);
        rewardRules = Map.copyOf(rewardRules);
    }

    public ConfiguredTable rateTable(String id, int version) {
        ConfiguredTable table = rateTables.get(new VersionRef(id, version));
        if (table == null) {
            throw new IllegalArgumentException("No rate table " + id + " v" + version);
        }
        return table;
    }

    public RewardRuleSet rewardRules(String id, int version) {
        RewardRuleSet rules = rewardRules.get(new VersionRef(id, version));
        if (rules == null) {
            throw new IllegalArgumentException("No reward rules " + id + " v" + version);
        }
        return rules;
    }

    /** The item tags, as reward rules read them. */
    public ItemCatalog itemCatalog() {
        Map<ItemId, Set<Tag>> tags = new HashMap<>();
        items.forEach((id, item) -> tags.put(id, item.tags()));
        return ItemCatalog.of(tags);
    }
}
