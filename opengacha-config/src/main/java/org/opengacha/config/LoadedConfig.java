package org.opengacha.config;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.BannerTypeId;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.CurrencyId;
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
        Map<VersionRef, RewardRuleSet> rewardRules,
        Map<BannerTypeId, BannerTypeDef> bannerTypes,
        Map<BannerId, BannerDef> banners,
        Map<CurrencyId, CurrencyDef> currencies,
        Map<String, AcquisitionRulesDef> acquisitionRules,
        Map<String, GrantSourceDef> grantSources,
        Map<String, ShopDef> shops,
        @Nullable StoreProductsDef storeProducts,
        @Nullable PriceCatalogDef priceCatalog,
        @Nullable JurisdictionPoliciesDef jurisdictionPolicies,
        @Nullable DropTypesDef dropTypes,
        java.util.List<CampaignDef> campaigns) {

    /**
     * Whether it holds campaigns and nothing else. Campaigns come and go while the rest of the
     * configuration stays, so they can be imported on their own.
     */
    public boolean onlyCampaigns() {
        return !campaigns.isEmpty() && categories.isEmpty() && items.isEmpty() && pools.isEmpty() && pityPools.isEmpty()
                && rateTables.isEmpty() && rewardRules.isEmpty() && bannerTypes.isEmpty() && banners.isEmpty() && currencies.isEmpty()
                && acquisitionRules.isEmpty() && grantSources.isEmpty() && shops.isEmpty() && storeProducts == null
                && priceCatalog == null && jurisdictionPolicies == null && dropTypes == null;
    }

    public LoadedConfig {
        campaigns = java.util.List.copyOf(campaigns);
        acquisitionRules = Map.copyOf(acquisitionRules);
        grantSources = Map.copyOf(grantSources);
        shops = Map.copyOf(shops);
        currencies = Map.copyOf(currencies);
        bannerTypes = Map.copyOf(bannerTypes);
        banners = Map.copyOf(banners);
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

    /** The tags reward rules see for a banner: its own and its type's. */
    public Set<Tag> bannerTags(BannerId banner) {
        BannerDef def = banners.get(banner);
        if (def == null) {
            throw new IllegalArgumentException("No banner " + banner);
        }
        Set<Tag> tags = new java.util.TreeSet<>(java.util.Comparator.comparing(Tag::value));
        tags.addAll(def.tags());
        tags.addAll(bannerTypes.get(def.type()).tags());
        return Set.copyOf(tags);
    }

    /** The item tags, as reward rules read them. */
    public ItemCatalog itemCatalog() {
        Map<ItemId, Set<Tag>> tags = new HashMap<>();
        items.forEach((id, item) -> tags.put(id, item.tags()));
        return ItemCatalog.of(tags);
    }
}
