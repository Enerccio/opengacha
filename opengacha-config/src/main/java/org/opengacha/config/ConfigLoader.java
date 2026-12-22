package org.opengacha.config;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.BannerTypeId;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.FundingSource;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.PoolId;
import org.opengacha.common.id.RateTableId;
import org.opengacha.common.id.RuleSetId;
import org.opengacha.common.id.Tag;
import org.opengacha.common.value.Amount;
import org.opengacha.common.value.Ppm;
import org.opengacha.config.yaml.Location;
import org.opengacha.config.yaml.YamlNode;
import org.opengacha.engine.PityTrigger;
import org.opengacha.engine.rules.Action;
import org.opengacha.engine.rules.Condition;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.rules.Rule;
import org.opengacha.engine.rules.RuleGroup;
import org.opengacha.engine.table.Branch;
import org.opengacha.engine.table.BranchId;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.FeaturedItem;
import org.opengacha.engine.table.Guarantee;
import org.opengacha.engine.table.InvalidRateTableException;
import org.opengacha.engine.table.OffRate;
import org.opengacha.engine.table.PityCurve;
import org.opengacha.engine.table.PityRule;
import org.opengacha.engine.table.Pool;
import org.opengacha.engine.table.PoolEntry;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;
import org.opengacha.engine.table.WeightedPool;

/**
 * Loads configuration files into the engine model.
 *
 * <p>A file holds one or more YAML documents. Each document is a mapping with any of the sections
 * {@code categories}, {@code items}, {@code pools}, {@code pity_pools}, {@code rate_table} and
 * {@code reward_rules}. Definitions can refer to each other across files. Everything is checked
 * and every problem is reported at once, with file, line and path; unknown keys are problems.
 */
public final class ConfigLoader {

    private static final int MAX_RARITY = 1_000;
    private static final Pattern TIER_PROBLEM = Pattern.compile("^tier (\\d+)");

    private record RawDef(VersionRef ref, Fields fields) {}

    private record RawPool(PoolId id, Location keyLocation, YamlNode node) {}

    private record RawBanner(YamlNode node) {}

    private record RawEntry(YamlNode.Entry entry, String path) {}

    private final Problems problems = new Problems();
    private final Values values = new Values(problems);
    private final Map<CategoryId, CategoryDef> categories = new LinkedHashMap<>();
    private final Map<ItemId, ItemDef> items = new LinkedHashMap<>();
    private final List<RawPool> rawPools = new ArrayList<>();
    private final Map<PoolId, Pool> pools = new LinkedHashMap<>();
    private final Map<PityPoolId, PityPoolDef> pityPools = new LinkedHashMap<>();
    private final Map<VersionRef, RawDef> rawTables = new LinkedHashMap<>();
    private final Map<VersionRef, RawDef> rawRules = new LinkedHashMap<>();
    private final Map<VersionRef, Optional<ConfiguredTable>> tables = new LinkedHashMap<>();
    private final Map<VersionRef, Optional<RewardRuleSet>> ruleSets = new LinkedHashMap<>();
    private final Deque<String> resolving = new ArrayDeque<>();
    private final Map<BannerTypeId, BannerTypeDef> bannerTypes = new LinkedHashMap<>();
    private final List<RawBanner> rawBanners = new ArrayList<>();
    private final List<RawEntry> rawAcquisition = new ArrayList<>();
    private final Map<String, AcquisitionRulesDef> acquisitionRules = new LinkedHashMap<>();
    private final Map<String, GrantSourceDef> grantSources = new LinkedHashMap<>();
    private final Map<String, ShopDef> shops = new LinkedHashMap<>();
    private final List<YamlNode> rawStoreProducts = new ArrayList<>();
    private @Nullable StoreProductsDef storeProducts;
    private final List<YamlNode> rawPriceCatalogs = new ArrayList<>();
    private @Nullable PriceCatalogDef priceCatalog;
    private @Nullable JurisdictionPoliciesDef jurisdictionPolicies;
    private @Nullable DropTypesDef dropTypes;
    private final Map<String, CampaignDef> campaigns = new LinkedHashMap<>();
    private final Map<BannerId, BannerDef> banners = new LinkedHashMap<>();
    private final Map<CurrencyId, CurrencyDef> currencies = new LinkedHashMap<>();
    private final Set<PoolId> knownPoolIds = new HashSet<>();

    private ConfigLoader() {}

    /** @throws InvalidConfigException listing every problem, if there are any */
    public static LoadedConfig load(List<ConfigSource> sources) {
        ConfigLoader loader = new ConfigLoader();
        for (ConfigSource source : sources) {
            for (YamlNode document : YamlParser.parse(source, loader.problems)) {
                loader.collect(document);
            }
        }
        loader.resolve();
        loader.problems.throwIfAny();
        Map<VersionRef, ConfiguredTable> tables = new LinkedHashMap<>();
        // in definition order, not resolution order
        loader.rawTables.keySet().forEach(ref -> loader.tables.get(ref).ifPresent(found -> tables.put(ref, found)));
        Map<VersionRef, RewardRuleSet> rules = new LinkedHashMap<>();
        loader.rawRules.keySet().forEach(ref -> loader.ruleSets.get(ref).ifPresent(found -> rules.put(ref, found)));
        return new LoadedConfig(loader.categories, loader.items, loader.pools, loader.pityPools, tables, rules,
                loader.bannerTypes, loader.banners, loader.currencies, loader.acquisitionRules, loader.grantSources,
                loader.shops, loader.storeProducts, loader.priceCatalog, loader.jurisdictionPolicies,
                loader.dropTypes, List.copyOf(loader.campaigns.values()));
    }

    public static LoadedConfig load(ConfigSource... sources) {
        return load(List.of(sources));
    }

    // ---------------------------------------------------------------- collecting

    private void collect(YamlNode document) {
        Fields top = Fields.of(document, "", problems);
        if (top == null) {
            return;
        }
        forEachEntry(top.optional("categories"), "categories", this::category);
        forEachEntry(top.optional("items"), "items", this::item);
        forEachEntry(top.optional("pools"), "pools", (entry, path) -> {
            PoolId id = parse(entry.key(), entry.keyLocation(), path, PoolId::new);
            if (id != null && knownPoolIds.add(id)) {
                rawPools.add(new RawPool(id, entry.keyLocation(), entry.value()));
            } else if (id != null) {
                problems.add(entry.keyLocation(), path, "pool " + id + " is defined more than once");
            }
        });
        forEachEntry(top.optional("pity_pools"), "pity_pools", this::pityPool);
        rawDefinition(top.optional("rate_table"), "rate_table", rawTables);
        rawDefinition(top.optional("reward_rules"), "reward_rules", rawRules);
        forEachEntry(top.optional("banner_types"), "banner_types", this::bannerType);
        forEachEntry(top.optional("currencies"), "currencies", this::currency);
        forEachEntry(top.optional("acquisition_rules"), "acquisition_rules", (entry, path) -> rawAcquisition.add(new RawEntry(entry, path)));
        forEachEntry(top.optional("grant_sources"), "grant_sources", this::grantSource);
        YamlNode banner = top.optional("banner");
        if (banner != null) {
            rawBanners.add(new RawBanner(banner));
        }
        YamlNode shop = top.optional("shop");
        if (shop != null) {
            shop(shop);
        }
        YamlNode products = top.optional("store_products");
        if (products != null) {
            rawStoreProducts.add(products);
        }
        YamlNode prices = top.optional("price_catalog");
        if (prices != null) {
            rawPriceCatalogs.add(prices);
        }
        YamlNode policies = top.optional("jurisdiction_policies");
        if (policies != null) {
            jurisdictionPolicies(policies);
        }
        YamlNode drops = top.optional("drop_types");
        if (drops != null) {
            dropTypes(drops);
        }
        for (CampaignDef.Kind kind : CampaignDef.Kind.values()) {
            String section = kind == CampaignDef.Kind.MAIL ? "mail_campaign" : "promo_campaign";
            YamlNode campaign = top.optional(section);
            if (campaign != null) {
                campaign(kind, section, campaign);
            }
        }
        top.finish();
    }

    private void category(YamlNode.Entry entry, String path) {
        CategoryId id = parse(entry.key(), entry.keyLocation(), path, CategoryId::new);
        Fields fields = Fields.of(entry.value(), path, problems);
        if (id == null || fields == null) {
            return;
        }
        String acquisition = null;
        YamlNode acquisitionNode = fields.optional("acquisition");
        if (acquisitionNode != null) {
            acquisition = reference(acquisitionNode, fields.path("acquisition"));
        }
        fields.finish();
        if (categories.containsKey(id)) {
            problems.add(entry.keyLocation(), path, "category " + id + " is already defined at " + categories.get(id).location());
            return;
        }
        categories.put(id, new CategoryDef(id, acquisition, entry.keyLocation()));
    }

    private void item(YamlNode.Entry entry, String path) {
        ItemId id = parse(entry.key(), entry.keyLocation(), path, ItemId::new);
        Fields fields = Fields.of(entry.value(), path, problems);
        if (id == null || fields == null) {
            return;
        }
        CategoryId category = values.parsed(fields.required("category"), fields.path("category"), CategoryId::new);
        Integer rarity = values.integer(fields.required("rarity"), fields.path("rarity"), 0, MAX_RARITY);
        Set<Tag> tags = slugs(fields.optional("tags"), fields.path("tags"), Tag::new);
        fields.finish();
        if (items.containsKey(id)) {
            problems.add(entry.keyLocation(), path, "item " + id + " is already defined at " + items.get(id).location());
            return;
        }
        if (category != null && rarity != null) {
            items.put(id, new ItemDef(id, category, rarity, tags, entry.keyLocation()));
        }
    }

    private void pityPool(YamlNode.Entry entry, String path) {
        PityPoolId id = parse(entry.key(), entry.keyLocation(), path, PityPoolId::new);
        Fields fields = Fields.of(entry.value(), path, problems);
        if (id == null || fields == null) {
            return;
        }
        Set<Tag> tags = slugs(fields.optional("tags"), fields.path("tags"), Tag::new);
        Set<CounterKey> counters = slugs(fields.required("counters"), fields.path("counters"), CounterKey::new);
        fields.finish();
        if (pityPools.containsKey(id)) {
            problems.add(entry.keyLocation(), path, "pity pool " + id + " is already defined at " + pityPools.get(id).location());
            return;
        }
        pityPools.put(id, new PityPoolDef(id, tags, counters, entry.keyLocation()));
    }

    private void rawDefinition(@Nullable YamlNode node, String section, Map<VersionRef, RawDef> target) {
        Fields fields = Fields.of(node, section, problems);
        if (fields == null) {
            return;
        }
        String id = values.text(fields.required("id"), section + ".id");
        Integer version = values.integer(fields.required("version"), section + ".version", 1, Integer.MAX_VALUE);
        if (id == null || version == null) {
            return;
        }
        VersionRef ref = new VersionRef(id, version);
        Fields named = Fields.of(node, section + "(" + ref + ")", problems);
        named.optional("id");
        named.optional("version");
        RawDef existing = target.get(ref);
        if (existing != null) {
            problems.add(fields.location(), section, section + " " + ref + " is already defined at " + existing.fields().location());
            return;
        }
        target.put(ref, new RawDef(ref, named));
    }

    // ---------------------------------------------------------------- resolving

    private void resolve() {
        for (ItemDef item : items.values()) {
            if (!categories.containsKey(item.category())) {
                problems.add(item.location(), "items." + item.id() + ".category", "unknown category " + item.category());
            }
        }
        for (RawPool raw : rawPools) {
            pool(raw);
        }
        for (RawDef raw : rawRules.values()) {
            resolveRules(raw.ref(), raw.fields().location(), "reward_rules");
        }
        for (RawDef raw : rawTables.values()) {
            resolveTable(raw.ref(), raw.fields().location(), "rate_table");
        }
        for (BannerTypeDef type : bannerTypes.values()) {
            PityPoolDef pool = pityPools.get(type.pityPool());
            String path = "banner_types." + type.id();
            if (pool == null) {
                problems.add(type.location(), path + ".pity_pool", "unknown pity pool " + type.pityPool());
            } else if (!pool.tags().containsAll(type.tags())) {
                problems.add(type.location(), path, "tags " + sortedTags(type.tags()) + " must be a subset of pity pool "
                        + pool.id() + "'s tags " + sortedTags(pool.tags()));
            }
        }
        for (RawBanner raw : rawBanners) {
            banner(raw.node());
        }
        checkCurrencies();
        for (RawEntry raw : rawAcquisition) {
            acquisitionRules(raw.entry(), raw.path());
        }
        rawStoreProducts.forEach(this::storeProducts);
        rawPriceCatalogs.forEach(this::priceCatalog);
        checkExchangeCycles();
    }

    // ---------------------------------------------------------------- acquisition rules

    private void acquisitionRules(YamlNode.Entry entry, String path) {
        String id = parse(entry.key(), entry.keyLocation(), path, text -> {
            new Tag(text); // slug rules
            return text;
        });
        Fields fields = Fields.of(entry.value(), path, problems);
        if (id == null || fields == null) {
            return;
        }
        int before = problems.size();
        Integer version = values.integer(fields.required("version"), fields.path("version"), 1, Integer.MAX_VALUE);
        Map<Integer, AcquisitionRulesDef.Rule> byRarity = new java.util.TreeMap<>();
        YamlNode rarities = fields.optional("by_rarity");
        if (rarities instanceof YamlNode.MapNode map) {
            for (YamlNode.Entry rarityEntry : map.entries().values()) {
                String rarityPath = fields.path("by_rarity") + "." + rarityEntry.key();
                Integer rarity = parse(rarityEntry.key(), rarityEntry.keyLocation(), rarityPath, ConfigLoader::rarity);
                AcquisitionRulesDef.Rule rule = acquisitionRule(rarityEntry.value(), rarityPath, AcquisitionRulesDef.Rule.UNLIMITED);
                if (rarity != null && rule != null) {
                    byRarity.put(rarity, rule);
                }
            }
        } else if (rarities != null) {
            problems.add(rarities.location(), fields.path("by_rarity"), "expected a mapping of rarities to rules");
        }
        Map<ItemId, AcquisitionRulesDef.Rule> overrides = new LinkedHashMap<>();
        YamlNode overrideNode = fields.optional("overrides");
        if (overrideNode instanceof YamlNode.MapNode map) {
            for (YamlNode.Entry itemEntry : map.entries().values()) {
                String itemPath = fields.path("overrides") + "." + itemEntry.key();
                ItemId itemId = parse(itemEntry.key(), itemEntry.keyLocation(), itemPath, ItemId::new);
                if (itemId == null) {
                    continue;
                }
                ItemDef item = items.get(itemId);
                if (item == null) {
                    problems.add(itemEntry.keyLocation(), itemPath, "unknown item " + itemId);
                    continue;
                }
                CategoryDef category = categories.get(item.category());
                if (category == null || !id.equals(category.acquisition())) {
                    problems.add(itemEntry.keyLocation(), itemPath, "item " + itemId + " is in category " + item.category()
                            + ", which does not use acquisition rules " + id);
                    continue;
                }
                AcquisitionRulesDef.Rule base = byRarity.getOrDefault(item.rarity(), AcquisitionRulesDef.Rule.UNLIMITED);
                AcquisitionRulesDef.Rule rule = acquisitionRule(itemEntry.value(), itemPath, base);
                if (rule != null) {
                    overrides.put(itemId, rule);
                }
            }
        } else if (overrideNode != null) {
            problems.add(overrideNode.location(), fields.path("overrides"), "expected a mapping of item IDs to rules");
        }
        fields.finish();
        if (version == null || problems.size() > before) {
            return;
        }
        if (acquisitionRules.containsKey(id)) {
            problems.add(entry.keyLocation(), path, "acquisition rules " + id + " are already defined at "
                    + acquisitionRules.get(id).location() + "; a bundle holds one version of each");
            return;
        }
        acquisitionRules.put(id, new AcquisitionRulesDef(id, version, byRarity, overrides, entry.keyLocation()));
    }

    private static Integer rarity(String text) {
        try {
            int rarity = Integer.parseInt(text);
            if (rarity >= 0 && rarity <= 1000) {
                return rarity;
            }
        } catch (NumberFormatException e) {
            // reported below
        }
        throw new IllegalArgumentException("expected a rarity from 0 to 1000, got '" + text + "'");
    }

    /** A rule; fields left out keep the base's value. */
    private AcquisitionRulesDef.@Nullable Rule acquisitionRule(YamlNode node, String path, AcquisitionRulesDef.Rule base) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        int before = problems.size();
        Integer maxCopies = base.maxCopies();
        YamlNode maxNode = fields.optional("max_copies");
        if (maxNode != null) {
            maxCopies = values.integer(maxNode, fields.path("max_copies"), 1, 1_000_000);
        }
        List<AcquisitionRulesDef.CurrencyGrant> onDuplicate = base.onDuplicate();
        YamlNode duplicateNode = fields.optional("on_duplicate");
        if (duplicateNode != null) {
            Fields duplicate = Fields.of(duplicateNode, fields.path("on_duplicate"), problems);
            if (duplicate != null) {
                onDuplicate = currencyGrants(duplicate.optional("grant"), duplicate.path("grant"));
                duplicate.finish();
            }
        }
        List<AcquisitionRulesDef.CurrencyGrant> onMaxed = base.onMaxed();
        YamlNode maxedNode = fields.optional("on_maxed");
        if (maxedNode != null) {
            Fields maxed = Fields.of(maxedNode, fields.path("on_maxed"), problems);
            if (maxed != null) {
                YamlNode convert = maxed.optional("convert");
                if (convert != null && !Boolean.TRUE.equals(values.bool(convert, maxed.path("convert")))) {
                    problems.add(convert.location(), maxed.path("convert"),
                            "copies beyond max_copies are never kept, so convert can only be true; leave out max_copies for no limit");
                }
                onMaxed = currencyGrants(maxed.optional("grant"), maxed.path("grant"));
                maxed.finish();
                if (maxCopies == null) {
                    problems.add(maxedNode.location(), fields.path("on_maxed"), "on_maxed needs max_copies");
                }
            }
        }
        fields.finish();
        return problems.size() > before ? null : new AcquisitionRulesDef.Rule(maxCopies, onDuplicate, onMaxed);
    }

    /** {@code grant: {currency, amount}} or a list of them. */
    private List<AcquisitionRulesDef.CurrencyGrant> currencyGrants(@Nullable YamlNode node, String path) {
        List<AcquisitionRulesDef.CurrencyGrant> grants = new ArrayList<>();
        if (node == null) {
            return grants;
        }
        List<YamlNode> nodes = node instanceof YamlNode.ListNode ? values.list(node, path) : List.of(node);
        if (nodes == null) {
            return grants;
        }
        Set<CurrencyId> seen = new LinkedHashSet<>();
        for (YamlNode grantNode : nodes) {
            Fields fields = Fields.of(grantNode, path, problems);
            if (fields == null) {
                continue;
            }
            CurrencyId currency = values.parsed(fields.required("currency"), fields.path("currency"), CurrencyId::new);
            Long amount = values.integer(fields.required("amount"), fields.path("amount"), 1L, 1_000_000_000_000L);
            fields.finish();
            if (currency != null && amount != null) {
                if (!seen.add(currency)) {
                    problems.add(grantNode.location(), path, "grants " + currency + " twice; add the amounts up");
                } else {
                    grants.add(new AcquisitionRulesDef.CurrencyGrant(currency, amount));
                }
            }
        }
        return grants;
    }

    // ---------------------------------------------------------------- store products

    private void storeProducts(YamlNode node) {
        Fields fields = Fields.of(node, "store_products", problems);
        if (fields == null) {
            return;
        }
        int before = problems.size();
        Integer version = values.integer(fields.required("version"), fields.path("version"), 1, Integer.MAX_VALUE);
        List<StoreProductsDef.Product> products = new ArrayList<>();
        Map<String, String> listed = new java.util.HashMap<>();
        YamlNode productsNode = fields.required("products");
        forEachEntry(productsNode, fields.path("products"), (entry, path) -> {
            StoreProductsDef.Product product = storeProduct(entry, path);
            if (product == null) {
                return;
            }
            product.storeIds().forEach((store, storeId) -> {
                String other = listed.putIfAbsent(store + ":" + storeId, product.id());
                if (other != null) {
                    problems.add(entry.keyLocation(), path, "store ID " + storeId + " is already used by product " + other);
                }
            });
            products.add(product);
        });
        fields.finish();
        if (version == null || problems.size() > before) {
            return;
        }
        if (products.isEmpty()) {
            problems.add(fields.location(), fields.path("products"), "a product list needs at least one product");
        } else if (storeProducts != null) {
            problems.add(fields.location(), "store_products", "store products are already defined at " + storeProducts.location()
                    + "; a bundle holds one version");
        } else {
            storeProducts = new StoreProductsDef(version, products, fields.location());
        }
    }

    private StoreProductsDef.@Nullable Product storeProduct(YamlNode.Entry entry, String path) {
        String id = parse(entry.key(), entry.keyLocation(), path, ConfigLoader::slug);
        Fields fields = Fields.of(entry.value(), path, problems);
        if (id == null || fields == null) {
            return null;
        }
        int before = problems.size();
        Map<StoreProductsDef.Store, String> storeIds = new LinkedHashMap<>();
        Fields stores = Fields.of(fields.required("store_ids"), fields.path("store_ids"), problems);
        if (stores != null) {
            for (StoreProductsDef.Store store : StoreProductsDef.Store.values()) {
                String key = store.name().toLowerCase(java.util.Locale.ROOT);
                String storeId = values.parsed(stores.optional(key), stores.path(key), text -> {
                    if (!text.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,254}")) {
                        throw new IllegalArgumentException("a store product ID has 1-255 letters, digits, '.', '_' or '-', got '" + text + "'");
                    }
                    return text;
                });
                if (storeId != null) {
                    storeIds.put(store, storeId);
                }
            }
            stores.finish();
            if (storeIds.isEmpty() && problems.size() == before) {
                problems.add(stores.location(), fields.path("store_ids"), "a product needs an ID in at least one store");
            }
        }
        List<StoreProductsDef.Grant> grants = new ArrayList<>();
        forEachEntry(fields.required("grants"), fields.path("grants"), (grant, grantPath) -> {
            Long amount = values.integer(grant.value(), grantPath, 1L, 1_000_000_000L);
            CurrencyDef currency = currencies.values().stream()
                    .filter(def -> def.fundingSources().contains(grant.key())).findFirst().orElse(null);
            if (currency == null) {
                problems.add(grant.keyLocation(), grantPath, "unknown currency; write <premium currency>_paid,"
                        + " <premium currency>_free, or the ID of another currency");
            } else if (amount != null) {
                boolean paid = currency.kind() == CurrencyDef.Kind.PREMIUM && grant.key().endsWith("_paid");
                grants.add(new StoreProductsDef.Grant(currency.id(), paid, amount));
            }
        });
        fields.finish();
        if (problems.size() == before && grants.stream().filter(StoreProductsDef.Grant::paid).count() != 1) {
            problems.add(fields.location(), fields.path("grants"), "a product grants exactly one paid currency (<currency>_paid)");
        }
        return problems.size() > before ? null : new StoreProductsDef.Product(id, storeIds, grants, entry.keyLocation());
    }

    // ---------------------------------------------------------------- prices and policies

    private void priceCatalog(YamlNode node) {
        Fields fields = Fields.of(node, "price_catalog", problems);
        if (fields == null) {
            return;
        }
        int before = problems.size();
        Integer version = values.integer(fields.required("version"), fields.path("version"), 1, Integer.MAX_VALUE);
        String defaultCurrency = values.parsed(fields.required("default_currency"), fields.path("default_currency"), ConfigLoader::moneyCurrency);
        Integer warning = fields.has("leftover_warning_percent")
                ? values.integer(fields.optional("leftover_warning_percent"), fields.path("leftover_warning_percent"), 0, 10_000)
                : Integer.valueOf(20);
        List<PriceCatalogDef.Pack> packs = new ArrayList<>();
        forEachEntry(fields.required("packs"), fields.path("packs"), (entry, path) -> {
            PriceCatalogDef.Pack pack = pricePack(entry, path);
            if (pack != null) {
                packs.add(pack);
            }
        });
        fields.finish();
        if (version == null || defaultCurrency == null || warning == null || problems.size() > before) {
            return;
        }
        if (packs.isEmpty()) {
            problems.add(fields.location(), fields.path("packs"), "a price catalog needs at least one pack");
            return;
        }
        // an estimate needs a pack at its normal price wherever anything is sold, and the default currency everywhere
        Set<String> sold = new java.util.TreeSet<>();
        Set<String> normal = new HashSet<>();
        for (PriceCatalogDef.Pack pack : packs) {
            pack.prices().forEach((store, prices) -> {
                String place = pack.currency() + " on " + store.name().toLowerCase(java.util.Locale.ROOT) + " in ";
                sold.add(place + defaultCurrency);
                prices.keySet().forEach(currency -> {
                    sold.add(place + currency);
                    if (!pack.promotional()) {
                        normal.add(place + currency);
                    }
                });
            });
        }
        sold.removeAll(normal);
        if (!sold.isEmpty()) {
            problems.add(fields.location(), fields.path("packs"), "no pack that is not promotional has a price for "
                    + String.join(", ", sold) + ", so nothing there could be estimated");
        } else if (priceCatalog != null) {
            problems.add(fields.location(), "price_catalog", "a price catalog is already defined at " + priceCatalog.location()
                    + "; a bundle holds one version");
        } else {
            priceCatalog = new PriceCatalogDef(version, defaultCurrency, warning, packs, fields.location());
        }
    }

    private PriceCatalogDef.@Nullable Pack pricePack(YamlNode.Entry entry, String path) {
        Fields fields = Fields.of(entry.value(), path, problems);
        if (fields == null) {
            return null;
        }
        int before = problems.size();
        StoreProductsDef.Product product = storeProducts == null ? null
                : storeProducts.products().stream().filter(p -> p.id().equals(entry.key())).findFirst().orElse(null);
        if (product == null) {
            problems.add(entry.keyLocation(), path, "unknown store product " + entry.key());
        }
        Boolean promotional = fields.has("promotional") ? values.bool(fields.optional("promotional"), fields.path("promotional")) : Boolean.FALSE;
        Map<StoreProductsDef.Store, Map<String, Long>> prices = new LinkedHashMap<>();
        Fields stores = Fields.of(fields.required("prices"), fields.path("prices"), problems);
        if (stores != null) {
            for (StoreProductsDef.Store store : StoreProductsDef.Store.values()) {
                String key = store.name().toLowerCase(java.util.Locale.ROOT);
                YamlNode node = stores.optional(key);
                if (node == null) {
                    continue;
                }
                if (product != null && !product.storeIds().containsKey(store)) {
                    problems.add(stores.keyLocation(key), stores.path(key), "product " + product.id() + " is not sold there");
                }
                Map<String, Long> byCurrency = new LinkedHashMap<>();
                forEachEntry(node, stores.path(key), (price, pricePath) -> {
                    String currency = parse(price.key(), price.keyLocation(), pricePath, ConfigLoader::moneyCurrency);
                    Long amount = values.integer(price.value(), pricePath, 1L, 1_000_000_000_000L);
                    if (currency != null && amount != null) {
                        byCurrency.put(currency, amount);
                    }
                });
                if (!byCurrency.isEmpty()) {
                    prices.put(store, byCurrency);
                }
            }
            stores.finish();
            if (prices.isEmpty() && problems.size() == before) {
                problems.add(stores.location(), fields.path("prices"), "a pack needs a price in at least one store");
            }
        }
        fields.finish();
        if (product == null || promotional == null || problems.size() > before) {
            return null;
        }
        StoreProductsDef.Grant paid = product.grants().stream().filter(StoreProductsDef.Grant::paid).findFirst().orElseThrow();
        long bonus = product.grants().stream().filter(g -> !g.paid() && g.currency().equals(paid.currency()))
                .mapToLong(StoreProductsDef.Grant::amount).sum();
        return new PriceCatalogDef.Pack(product.id(), paid.currency(), paid.amount(), bonus, promotional, prices);
    }

    private static String moneyCurrency(String text) {
        try {
            return java.util.Currency.getInstance(text).getCurrencyCode();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("expected an ISO 4217 currency code such as EUR, got '" + text + "'");
        }
    }

    private static String country(String text) {
        if (!Set.of(java.util.Locale.getISOCountries()).contains(text)) {
            throw new IllegalArgumentException("expected an ISO 3166-1 country code such as DE, got '" + text + "'");
        }
        return text;
    }

    private void jurisdictionPolicies(YamlNode node) {
        Fields fields = Fields.of(node, "jurisdiction_policies", problems);
        if (fields == null) {
            return;
        }
        int before = problems.size();
        Integer version = values.integer(fields.required("version"), fields.path("version"), 1, Integer.MAX_VALUE);
        List<JurisdictionPoliciesDef.Policy> policies = new ArrayList<>();
        Map<String, String> covered = new LinkedHashMap<>();
        forEachEntry(fields.required("policies"), fields.path("policies"), (entry, path) -> {
            JurisdictionPoliciesDef.Policy policy = policy(entry, path);
            if (policy == null) {
                return;
            }
            if (!policy.id().equals(JurisdictionPoliciesDef.EU)) {
                for (String country : policy.countries()) {
                    String other = covered.putIfAbsent(country, policy.id());
                    if (other != null) {
                        problems.add(entry.keyLocation(), path, "country " + country + " is already covered by policy " + other);
                    }
                }
            }
            policies.add(policy);
        });
        fields.finish();
        if (version == null || problems.size() > before) {
            return;
        }
        if (policies.isEmpty()) {
            problems.add(fields.location(), fields.path("policies"), "at least one policy is needed");
        } else if (jurisdictionPolicies != null) {
            problems.add(fields.location(), "jurisdiction_policies", "jurisdiction policies are already defined at "
                    + jurisdictionPolicies.location() + "; a bundle holds one version");
        } else {
            jurisdictionPolicies = new JurisdictionPoliciesDef(version, policies, fields.location());
        }
    }

    private JurisdictionPoliciesDef.@Nullable Policy policy(YamlNode.Entry entry, String path) {
        Fields fields = Fields.of(entry.value(), path, problems);
        if (fields == null) {
            return null;
        }
        int before = problems.size();
        String id = entry.key();
        List<String> countries = new ArrayList<>();
        boolean fixed = id.equals(JurisdictionPoliciesDef.DEFAULT) || id.equals(JurisdictionPoliciesDef.EU) || id.matches("[A-Z]{2}");
        if (id.equals(JurisdictionPoliciesDef.EU)) {
            countries.addAll(JurisdictionPoliciesDef.EU_COUNTRIES);
        } else if (id.matches("[A-Z]{2}")) {
            String country = parse(id, entry.keyLocation(), path, ConfigLoader::country);
            if (country != null) {
                countries.add(country);
            }
        } else if (!fixed && !id.matches("[A-Za-z][A-Za-z0-9_]{0,63}")) {
            problems.add(entry.keyLocation(), path, "a policy name has 1-64 letters, digits and underscores");
        }
        if (fixed && fields.has("countries")) {
            fields.optional("countries");
            problems.add(fields.keyLocation("countries"), fields.path("countries"), "only a policy with a name of its own lists countries");
        } else if (!fixed) {
            List<YamlNode> nodes = values.list(fields.required("countries"), fields.path("countries"));
            for (YamlNode node : nodes == null ? List.<YamlNode>of() : nodes) {
                String country = values.parsed(node, fields.path("countries"), ConfigLoader::country);
                if (country != null) {
                    countries.add(country);
                }
            }
            if (nodes != null && nodes.isEmpty()) {
                problems.add(fields.location(), fields.path("countries"), "at least one country is needed");
            }
        }
        JurisdictionPoliciesDef.Policy none = JurisdictionPoliciesDef.Policy.NONE;
        var display = setting(fields, "show_money_estimate", JurisdictionPoliciesDef.MoneyDisplay.class, none.moneyEstimate());
        var method = setting(fields, "money_estimate_method", JurisdictionPoliciesDef.EstimateMethod.class, none.estimateMethod());
        var paidCurrency = none.paidCurrency();
        var paidRandom = none.paidRandomRewards();
        boolean unknownIsMinor = none.unknownAgeIsMinor();
        Fields minors = Fields.of(fields.optional("minors"), fields.path("minors"), problems);
        if (minors != null) {
            paidCurrency = setting(minors, "paid_currency", JurisdictionPoliciesDef.MinorRule.class, paidCurrency);
            paidRandom = setting(minors, "paid_random_rewards", JurisdictionPoliciesDef.MinorRule.class, paidRandom);
            if (minors.has("unknown_age")) {
                unknownIsMinor = "minor".equals(values.choice(minors.optional("unknown_age"), minors.path("unknown_age"), List.of("adult", "minor")));
            }
            minors.finish();
        }
        Boolean optOut = fields.has("opt_out_paid_random_rewards")
                ? values.bool(fields.optional("opt_out_paid_random_rewards"), fields.path("opt_out_paid_random_rewards"))
                : Boolean.valueOf(none.optOut());
        fields.finish();
        return problems.size() > before || optOut == null ? null
                : new JurisdictionPoliciesDef.Policy(id, countries, display, method, paidCurrency, paidRandom, unknownIsMinor, optOut);
    }

    /** An enum written in lower case; the fallback if the key is absent (or wrong, which is reported). */
    private <E extends Enum<E>> E setting(Fields fields, String key, Class<E> type, E fallback) {
        if (!fields.has(key)) {
            return fallback;
        }
        List<String> choices = java.util.Arrays.stream(type.getEnumConstants()).map(e -> e.name().toLowerCase(java.util.Locale.ROOT)).toList();
        String text = values.choice(fields.optional(key), fields.path(key), choices);
        return text == null ? fallback : type.getEnumConstants()[choices.indexOf(text)];
    }

    /** Currencies sold for each other in a circle have no price, and could be exchanged forever. */
    private void checkExchangeCycles() {
        Map<CurrencyId, Set<CurrencyId>> soldFor = new TreeMap<>(java.util.Comparator.comparing(CurrencyId::value));
        Map<CurrencyId, Location> where = new java.util.HashMap<>();
        shops.values().forEach(shop -> shop.offers().forEach(offer -> {
            // one offer selling a currency for itself is BundleChecks' to report
            if (offer.goods() instanceof ShopDef.Goods.Currency goods && !goods.currency().equals(offer.price().currency())) {
                soldFor.computeIfAbsent(goods.currency(), key -> new LinkedHashSet<>()).add(offer.price().currency());
                where.putIfAbsent(goods.currency(), offer.location());
            }
        }));
        for (CurrencyId start : soldFor.keySet()) {
            Set<CurrencyId> reached = new LinkedHashSet<>();
            Deque<CurrencyId> open = new ArrayDeque<>(soldFor.get(start));
            while (!open.isEmpty()) {
                CurrencyId next = open.pop();
                if (reached.add(next)) {
                    open.addAll(soldFor.getOrDefault(next, Set.of()));
                }
            }
            if (reached.contains(start)) {
                problems.add(where.get(start), "shop", "currency " + start + " can be exchanged for itself, through "
                        + reached.stream().map(CurrencyId::value).sorted().collect(java.util.stream.Collectors.joining(", ")));
                return;
            }
        }
    }

    // ---------------------------------------------------------------- shops

    private void shop(YamlNode node) {
        Fields fields = Fields.of(node, "shop", problems);
        if (fields == null) {
            return;
        }
        int before = problems.size();
        String id = values.parsed(fields.required("id"), fields.path("id"), ConfigLoader::slug);
        Integer version = values.integer(fields.required("version"), fields.path("version"), 1, Integer.MAX_VALUE);
        String path = id == null ? "shop" : "shop(" + id + ")";
        List<ShopDef.Offer> offers = new ArrayList<>();
        List<YamlNode> offerNodes = values.list(fields.required("offers"), fields.path("offers"));
        if (offerNodes != null) {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < offerNodes.size(); i++) {
                ShopDef.Offer offer = offer(offerNodes.get(i), path + ".offers[" + i + "]");
                if (offer != null && !seen.add(offer.id())) {
                    problems.add(offer.location(), path + ".offers[" + i + "]", "offer " + offer.id() + " is listed twice");
                } else if (offer != null) {
                    offers.add(offer);
                }
            }
            if (offerNodes.isEmpty()) {
                problems.add(fields.location(), fields.path("offers"), "a shop needs at least one offer");
            }
        }
        fields.finish();
        if (id == null || version == null || problems.size() > before) {
            return;
        }
        if (shops.containsKey(id)) {
            problems.add(fields.location(), path, "shop " + id + " is already defined at " + shops.get(id).location()
                    + "; a bundle holds one version of each");
            return;
        }
        shops.put(id, new ShopDef(id, version, offers, fields.location()));
    }

    private ShopDef.@Nullable Offer offer(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        int before = problems.size();
        String id = values.parsed(fields.required("id"), fields.path("id"), ConfigLoader::slug);
        List<String> kinds = new ArrayList<>();
        for (String kind : List.of("item", "items_from", "grant")) {
            if (fields.has(kind)) {
                kinds.add(kind);
            }
        }
        ShopDef.Goods goods = null;
        if (kinds.size() != 1) {
            problems.add(fields.location(), path, "an offer gives exactly one of 'item', 'items_from' or 'grant'"
                    + (kinds.isEmpty() ? "" : "; got " + String.join(", ", kinds)));
            kinds.forEach(fields::optional);
        } else {
            goods = switch (kinds.getFirst()) {
                case "item" -> {
                    ItemId item = values.parsed(fields.optional("item"), fields.path("item"), ItemId::new);
                    Integer count = fields.has("count") ? values.integer(fields.optional("count"), fields.path("count"), 1, 1_000) : Integer.valueOf(1);
                    yield item == null || count == null ? null : new ShopDef.Goods.Item(item, count);
                }
                case "items_from" -> {
                    Fields from = Fields.of(fields.optional("items_from"), fields.path("items_from"), problems);
                    if (from == null) {
                        yield null;
                    }
                    BannerId banner = values.parsed(from.required("banner"), from.path("banner"), BannerId::new);
                    Integer rarity = from.has("rarity") ? values.integer(from.optional("rarity"), from.path("rarity"), 0, MAX_RARITY) : null;
                    from.finish();
                    yield banner == null ? null : new ShopDef.Goods.Featured(banner, rarity);
                }
                default -> {
                    Fields grant = Fields.of(fields.optional("grant"), fields.path("grant"), problems);
                    if (grant == null) {
                        yield null;
                    }
                    CurrencyId currency = values.parsed(grant.required("currency"), grant.path("currency"), CurrencyId::new);
                    Long amount = values.integer(grant.required("amount"), grant.path("amount"), 1L, 1_000_000_000_000L);
                    grant.finish();
                    yield currency == null || amount == null ? null : new ShopDef.Goods.Currency(currency, amount);
                }
            };
        }
        if (!kinds.contains("item") && fields.has("count")) {
            fields.optional("count");
            problems.add(fields.keyLocation("count"), fields.path("count"), "count only goes with 'item'");
        }
        ShopDef.Price price = null;
        Fields priceFields = Fields.of(fields.required("price"), fields.path("price"), problems);
        if (priceFields != null) {
            CurrencyId currency = values.parsed(priceFields.required("currency"), priceFields.path("currency"), CurrencyId::new);
            Long amount = values.integer(priceFields.required("amount"), priceFields.path("amount"), 1L, 1_000_000_000_000L);
            priceFields.finish();
            price = currency == null || amount == null ? null : new ShopDef.Price(currency, amount);
        }
        ShopDef.Limit limit = null;
        YamlNode limitNode = fields.optional("limit");
        if (limitNode != null) {
            Fields limitFields = Fields.of(limitNode, fields.path("limit"), problems);
            if (limitFields != null) {
                Integer perPlayer = values.integer(limitFields.required("per_player"), limitFields.path("per_player"), 1, 1_000_000);
                String reset = limitFields.has("reset")
                        ? values.choice(limitFields.optional("reset"), limitFields.path("reset"), List.of("never", "daily", "weekly", "monthly"))
                        : "never";
                limitFields.finish();
                if (perPlayer != null && reset != null) {
                    limit = new ShopDef.Limit(perPlayer, ShopDef.Reset.valueOf(reset.toUpperCase(java.util.Locale.ROOT)));
                }
            }
        }
        ShopDef.Availability available = ShopDef.Availability.ALWAYS;
        YamlNode availableNode = fields.optional("available");
        if (availableNode != null) {
            Fields availableFields = Fields.of(availableNode, fields.path("available"), problems);
            if (availableFields != null) {
                java.time.Instant from = instant(availableFields, "from");
                java.time.Instant to = instant(availableFields, "to");
                BannerId banner = availableFields.has("while_banner_live")
                        ? values.parsed(availableFields.optional("while_banner_live"), availableFields.path("while_banner_live"), BannerId::new)
                        : null;
                availableFields.finish();
                if (from != null && to != null && !from.isBefore(to)) {
                    problems.add(availableNode.location(), fields.path("available"), "'from' must be before 'to'");
                }
                available = new ShopDef.Availability(from, to, banner);
            }
        }
        fields.finish();
        if (id == null || goods == null || price == null || problems.size() > before) {
            return null;
        }
        return new ShopDef.Offer(id, goods, price, limit, available, fields.location());
    }

    private java.time.@Nullable Instant instant(Fields fields, String key) {
        if (!fields.has(key)) {
            fields.optional(key);
            return null;
        }
        return values.parsed(fields.optional(key), fields.path(key),
                text -> dateTime(text, "an instant with an offset, e.g. 2027-01-15T02:00:00Z", java.time.OffsetDateTime::parse).toInstant());
    }

    private static String slug(String text) {
        new Tag(text); // slug rules
        return text;
    }

    // ---------------------------------------------------------------- campaigns and drops

    private void campaign(CampaignDef.Kind kind, String section, YamlNode node) {
        Fields fields = Fields.of(node, section, problems);
        if (fields == null) {
            return;
        }
        int before = problems.size();
        boolean mail = kind == CampaignDef.Kind.MAIL;
        String id = values.parsed(fields.required("id"), fields.path("id"),
                text -> matching(text, CampaignDef.ID, "a campaign ID starts with a letter and has up to 64 lower-case letters, digits, _ and -"));
        String source = fields.has("source") ? values.parsed(fields.optional("source"), fields.path("source"), text -> {
            if (!GrantSourceDef.ID.matcher(text).matches() || !text.equals(kind.source()) && !text.startsWith(kind.source() + ":")) {
                throw new IllegalArgumentException("a " + kind.label() + " uses the grant source " + kind.source() + " or "
                        + kind.source() + ":<name>, got '" + text + "'");
            }
            return text;
        }) : kind.source();
        String rewardsKey = mail ? "attachments" : "reward";
        List<RewardLineDef> rewards = mail && !fields.has(rewardsKey) ? List.of() : rewards(fields.required(rewardsKey), fields.path(rewardsKey));

        String windowKey = mail ? "claim_window" : "valid";
        String endKey = mail ? "until" : "to";
        java.time.Instant from = null;
        java.time.Instant until = null;
        Fields window = Fields.of(fields.required(windowKey), fields.path(windowKey), problems);
        if (window != null) {
            from = instant(window, "from");
            window.required(endKey);
            until = instant(window, endKey);
            window.finish();
            if (from != null && until != null && !until.isAfter(from)) {
                problems.add(window.location(), window.path(), "ends before it starts");
            }
        }
        CampaignDef.Eligibility eligibility = CampaignDef.Eligibility.EVERYONE;
        String eligibilityKey = mail ? "target" : "eligibility";
        Fields who = Fields.of(fields.optional(eligibilityKey), fields.path(eligibilityKey), problems);
        if (who != null) {
            eligibility = new CampaignDef.Eligibility(
                    List.copyOf(slugs(who.optional("regions"), who.path("regions"), ConfigLoader::slug)),
                    instant(who, "registered_before"),
                    List.copyOf(slugs(who.optional("account_classes"), who.path("account_classes"),
                            text -> choice(text, List.of("PLAYER", "TESTER", "STREAMER", "STAFF")))),
                    List.copyOf(slugs(who.optional("players"), who.path("players"), ConfigLoader::playerId)),
                    mail ? List.of() : List.copyOf(slugs(who.optional("platforms"), who.path("platforms"),
                            text -> choice(text, List.of("APPLE", "GOOGLE", "WEB")))));
            who.finish();
        }
        CampaignDef.Mail message = mail ? message(fields) : null;
        CampaignDef.Promo promo = mail ? null : promo(fields);
        String reason = values.text(fields.optional("reason"), fields.path("reason"));
        String incident = values.text(fields.optional("incident_ref"), fields.path("incident_ref"));
        fields.finish();
        if (problems.size() > before || id == null || source == null || until == null) {
            return;
        }
        CampaignDef campaign = new CampaignDef(kind, id, source, rewards, from, until, eligibility, message, promo, reason, incident, fields.location());
        CampaignDef other = campaigns.putIfAbsent(kind + " " + id, campaign);
        if (other != null) {
            problems.add(fields.location(), section, kind.label() + " " + id + " is already defined at " + other.location());
        }
    }

    private CampaignDef.@Nullable Mail message(Fields fields) {
        String title = values.text(fields.required("title"), fields.path("title"));
        String body = fields.has("body") ? values.text(fields.optional("body"), fields.path("body")) : "";
        return title == null || body == null ? null : new CampaignDef.Mail(title, body);
    }

    private CampaignDef.@Nullable Promo promo(Fields fields) {
        boolean unique = "unique".equals(values.choice(fields.required("type"), fields.path("type"), List.of("shared", "unique")));
        String code = null;
        Integer codes = 0;
        if (unique) {
            codes = values.integer(fields.required("codes"), fields.path("codes"), 1, 10_000_000);
        } else {
            code = values.parsed(fields.required("code"), fields.path("code"), text -> matching(CampaignDef.normalized(text), CampaignDef.CODE,
                    "a code has 4 to 32 letters and digits, besides dashes and spaces"));
        }
        Integer perPlayer = 1;
        Long total = null;
        Fields limits = Fields.of(fields.optional("limits"), fields.path("limits"), problems);
        if (limits != null) {
            if (limits.has("per_player")) {
                perPlayer = values.integer(limits.optional("per_player"), limits.path("per_player"), 1, 1_000);
            }
            total = values.integer(limits.optional("total"), limits.path("total"), 1L, Long.MAX_VALUE);
            limits.finish();
        }
        return codes == null || perPlayer == null ? null : new CampaignDef.Promo(code, codes, perPlayer, total);
    }

    private List<RewardLineDef> rewards(@Nullable YamlNode node, String path) {
        List<RewardLineDef> rewards = new ArrayList<>();
        List<YamlNode> nodes = values.list(node, path);
        if (nodes == null) {
            return rewards;
        }
        if (nodes.isEmpty()) {
            problems.add(node.location(), path, "at least one reward is needed");
        }
        for (int i = 0; i < nodes.size(); i++) {
            Fields fields = Fields.of(nodes.get(i), path + "[" + i + "]", problems);
            if (fields == null) {
                continue;
            }
            int before = problems.size();
            CurrencyId currency = values.parsed(fields.optional("currency"), fields.path("currency"), CurrencyId::new);
            ItemId item = values.parsed(fields.optional("item"), fields.path("item"), ItemId::new);
            Long amount = values.integer(fields.required("amount"), fields.path("amount"), 1L, Long.MAX_VALUE);
            fields.finish();
            if (problems.size() == before && amount != null) {
                RewardLineDef line = attempt(fields.location(), fields.path(), () -> new RewardLineDef(currency, item, amount));
                if (line != null) {
                    rewards.add(line);
                }
            }
        }
        return rewards;
    }

    private void dropTypes(YamlNode node) {
        Fields fields = Fields.of(node, "drop_types", problems);
        if (fields == null) {
            return;
        }
        int before = problems.size();
        Integer version = values.integer(fields.required("version"), fields.path("version"), 1, Integer.MAX_VALUE);
        List<DropTypesDef.DropType> types = new ArrayList<>();
        forEachEntry(fields.required("types"), fields.path("types"), (entry, path) -> {
            String id = parse(entry.key(), entry.keyLocation(), path, ConfigLoader::slug);
            Fields type = Fields.of(entry.value(), path, problems);
            if (id == null || type == null) {
                return;
            }
            type.required("on_abandon");
            var policy = setting(type, "on_abandon", DropTypesDef.OnAbandon.class, DropTypesDef.OnAbandon.PERSIST);
            java.time.Duration after = null;
            if (policy == DropTypesDef.OnAbandon.PERSIST) {
                if (type.has("abandon_after")) {
                    type.optional("abandon_after");
                    problems.add(type.keyLocation("abandon_after"), type.path("abandon_after"), "a drop that persists is never abandoned");
                }
            } else {
                after = values.parsed(type.required("abandon_after"), type.path("abandon_after"), ConfigLoader::duration);
            }
            Boolean playerClaim = type.has("player_claim") ? values.bool(type.optional("player_claim"), type.path("player_claim")) : Boolean.FALSE;
            List<DropTypesDef.Loot> loot = new ArrayList<>();
            List<YamlNode> nodes = values.list(type.optional("loot"), type.path("loot"));
            for (int i = 0; nodes != null && i < nodes.size(); i++) {
                Fields choice = Fields.of(nodes.get(i), type.path("loot") + "[" + i + "]", problems);
                if (choice != null) {
                    Integer weight = choice.has("weight") ? values.integer(choice.optional("weight"), choice.path("weight"), 1, 1_000_000) : Integer.valueOf(1);
                    List<RewardLineDef> rewards = rewards(choice.required("rewards"), choice.path("rewards"));
                    choice.finish();
                    if (weight != null) {
                        loot.add(new DropTypesDef.Loot(weight, rewards));
                    }
                }
            }
            if (loot.stream().mapToLong(DropTypesDef.Loot::weight).sum() > Integer.MAX_VALUE) {
                problems.add(entry.keyLocation(), path, "the weights add up to more than " + Integer.MAX_VALUE);
            }
            CampaignDef.Mail mail = null;
            if (policy == DropTypesDef.OnAbandon.MAIL) {
                Fields text = Fields.of(type.required("mail"), type.path("mail"), problems);
                if (text != null) {
                    mail = message(text);
                    text.finish();
                }
            }
            type.finish();
            types.add(new DropTypesDef.DropType(id, policy, after, Boolean.TRUE.equals(playerClaim), loot, mail));
        });
        fields.finish();
        if (version == null || problems.size() > before) {
            return;
        }
        if (dropTypes != null) {
            problems.add(fields.location(), "drop_types", "drop types are already defined at " + dropTypes.location() + "; a bundle holds one version");
        } else {
            dropTypes = new DropTypesDef(version, types, fields.location());
        }
    }

    private static java.time.Duration duration(String text) {
        Matcher matcher = Pattern.compile("([1-9][0-9]{0,5})([smhd])").matcher(text);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("expected a duration such as 30s, 10m, 12h or 7d, got '" + text + "'");
        }
        long amount = Long.parseLong(matcher.group(1));
        return switch (matcher.group(2)) {
            case "s" -> java.time.Duration.ofSeconds(amount);
            case "m" -> java.time.Duration.ofMinutes(amount);
            case "h" -> java.time.Duration.ofHours(amount);
            default -> java.time.Duration.ofDays(amount);
        };
    }

    private static String matching(String text, Pattern pattern, String expected) {
        if (!pattern.matcher(text).matches()) {
            throw new IllegalArgumentException(expected + "; got '" + text + "'");
        }
        return text;
    }

    private static String choice(String text, List<String> choices) {
        if (!choices.contains(text)) {
            throw new IllegalArgumentException("must be one of " + String.join(", ", choices) + ", got '" + text + "'");
        }
        return text;
    }

    private static org.opengacha.common.id.PlayerId playerId(String text) {
        if (!text.matches("[0-9]{1,18}|[0-9]{19}")) {
            throw new IllegalArgumentException("expected a player ID, got '" + text + "'");
        }
        try {
            return new org.opengacha.common.id.PlayerId(Long.parseLong(text));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("expected a player ID, got '" + text + "'");
        }
    }

    // ---------------------------------------------------------------- grant sources

    private void grantSource(YamlNode.Entry entry, String path) {
        String id = entry.key();
        if (!GrantSourceDef.ID.matcher(id).matches()) {
            problems.add(entry.keyLocation(), path, "a grant source is named <type> or <type>:<name>, where the type is one of "
                    + String.join(", ", GrantSourceDef.TYPES) + "; got '" + id + "'");
            return;
        }
        Fields fields = Fields.of(entry.value(), path, problems);
        if (fields == null) {
            return;
        }
        int before = problems.size();
        List<String> allowed = new ArrayList<>();
        List<YamlNode> allowedNodes = values.list(fields.required("allowed"), fields.path("allowed"));
        if (allowedNodes != null) {
            for (YamlNode subjectNode : allowedNodes) {
                String subject = values.text(subjectNode, fields.path("allowed"));
                if (subject == null) {
                    continue;
                }
                if (!GrantSourceDef.SUBJECT.matcher(subject).matches()) {
                    problems.add(subjectNode.location(), fields.path("allowed"),
                            "expected a currency ID or item:<item ID, prefix* or *>, got '" + subject + "'");
                } else if (allowed.contains(subject)) {
                    problems.add(subjectNode.location(), fields.path("allowed"), subject + " is listed twice");
                } else {
                    allowed.add(subject);
                }
            }
            if (allowedNodes.isEmpty()) {
                problems.add(fields.location(), fields.path("allowed"), "a grant source must be allowed to grant something");
            }
        }
        Map<String, Long> maxPerGrant = limits(fields.optional("max_per_grant"), fields.path("max_per_grant"), allowed);
        Map<String, Long> maxPerDay = limits(fields.optional("max_per_player_per_day"), fields.path("max_per_player_per_day"), allowed);
        Map<String, Long> approvalAbove = limits(fields.optional("approval_above"), fields.path("approval_above"), allowed);
        Set<String> requires = new java.util.TreeSet<>();
        YamlNode requiresNode = fields.optional("requires");
        if (requiresNode != null) {
            List<YamlNode> nodes = values.list(requiresNode, fields.path("requires"));
            if (nodes != null) {
                for (YamlNode field : nodes) {
                    String name = values.choice(field, fields.path("requires"), List.copyOf(new java.util.TreeSet<>(GrantSourceDef.REQUIRABLE)));
                    if (name != null) {
                        requires.add(name);
                    }
                }
            }
        }
        fields.finish();
        if (problems.size() > before) {
            return;
        }
        grantSources.put(id, new GrantSourceDef(id, allowed, maxPerGrant, maxPerDay, approvalAbove, requires, entry.keyLocation()));
    }

    private Map<String, Long> limits(@Nullable YamlNode node, String path, List<String> allowed) {
        Map<String, Long> limits = new LinkedHashMap<>();
        if (node == null) {
            return limits;
        }
        if (!(node instanceof YamlNode.MapNode map)) {
            problems.add(node.location(), path, "expected a mapping of subjects to limits");
            return limits;
        }
        for (YamlNode.Entry entry : map.entries().values()) {
            String entryPath = path + "." + entry.key();
            if (!allowed.contains(entry.key())) {
                problems.add(entry.keyLocation(), entryPath, entry.key() + " is not in allowed");
                continue;
            }
            Long limit = values.integer(entry.value(), entryPath, 1L, Long.MAX_VALUE);
            if (limit != null) {
                limits.put(entry.key(), limit);
            }
        }
        return limits;
    }

    // ---------------------------------------------------------------- currencies

    private void currency(YamlNode.Entry entry, String path) {
        CurrencyId id = parse(entry.key(), entry.keyLocation(), path, CurrencyId::new);
        Fields fields = Fields.of(entry.value(), path, problems);
        if (id == null || fields == null) {
            return;
        }
        int before = problems.size();
        String kindText = values.choice(fields.required("kind"), fields.path("kind"), List.of("premium", "standard", "token"));
        CurrencyDef.Scope scope = CurrencyDef.Scope.GLOBAL;
        YamlNode scopeNode = fields.optional("scope");
        if (scopeNode != null) {
            Fields scopeFields = Fields.of(scopeNode, fields.path("scope"), problems);
            if (scopeFields != null) {
                String type = values.choice(scopeFields.required("type"), scopeFields.path("type"),
                        List.of("global", "tag", "pool", "banner"));
                String ref = null;
                if (type != null && !type.equals("global")) {
                    ref = values.parsed(scopeFields.required(type), scopeFields.path(type), text -> {
                        new Tag(text); // the same slug rules for tags, pools and banners
                        return text;
                    });
                }
                scopeFields.finish();
                if (type != null) {
                    scope = new CurrencyDef.Scope(CurrencyDef.ScopeType.valueOf(type.toUpperCase()), ref);
                }
            }
        }
        YamlNode capNode = fields.optional("cap");
        Long cap = capNode == null ? null : values.integer(capNode, fields.path("cap"), 1L, Long.MAX_VALUE);
        YamlNode overflowNode = fields.optional("on_overflow");
        CurrencyDef.Policy overflow = overflowNode == null ? null
                : policy(overflowNode, fields.path("on_overflow"), List.of("convert", "discard"));
        YamlNode scopeEndNode = fields.optional("on_scope_end");
        CurrencyDef.Policy scopeEnd = scopeEndNode == null ? null
                : policy(scopeEndNode, fields.path("on_scope_end"), List.of("convert", "expire", "keep"));
        List<CurrencyDef.SpendGroup> spendOrder = CurrencyDef.DEFAULT_SPEND_ORDER;
        YamlNode orderNode = fields.optional("spend_order");
        if (orderNode != null) {
            List<YamlNode> groups = values.list(orderNode, fields.path("spend_order"));
            if (groups != null) {
                List<CurrencyDef.SpendGroup> order = new ArrayList<>();
                for (YamlNode group : groups) {
                    String name = values.choice(group, fields.path("spend_order"), List.of("free_expiring", "free", "paid"));
                    if (name != null) {
                        order.add(CurrencyDef.SpendGroup.valueOf(name.toUpperCase()));
                    }
                }
                if (new LinkedHashSet<>(order).size() != 3 || order.size() != 3) {
                    problems.add(orderNode.location(), fields.path("spend_order"),
                            "must list free_expiring, free and paid, each once");
                }
                spendOrder = order;
            }
        }
        fields.finish();
        if (kindText == null || problems.size() > before) {
            return;
        }
        CurrencyDef.Kind kind = CurrencyDef.Kind.valueOf(kindText.toUpperCase());
        if (kind == CurrencyDef.Kind.PREMIUM && (scope.type() != CurrencyDef.ScopeType.GLOBAL || cap != null)) {
            problems.add(fields.location(), path, "a premium currency is bought with money: it can have no scope and no cap");
        }
        if ((cap == null) != (overflow == null)) {
            problems.add(fields.location(), path, cap == null ? "on_overflow needs a cap" : "a cap needs on_overflow (convert or discard)");
        }
        boolean global = scope.type() == CurrencyDef.ScopeType.GLOBAL;
        if (global && scopeEnd != null) {
            problems.add(fields.location(), path, "a global currency never ends: remove on_scope_end");
        }
        if (!global && scopeEnd == null) {
            problems.add(fields.location(), path, "a scoped currency needs on_scope_end (convert, expire or keep); there is no default");
        }
        if (currencies.containsKey(id)) {
            problems.add(entry.keyLocation(), path, "currency " + id + " is already defined at " + currencies.get(id).location());
            return;
        }
        currencies.put(id, new CurrencyDef(id, kind, scope, cap, overflow, scopeEnd, spendOrder, entry.keyLocation()));
    }

    private CurrencyDef.@Nullable Policy policy(YamlNode node, String path, List<String> actions) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        String action = values.choice(fields.required("action"), fields.path("action"), actions);
        CurrencyDef.Policy policy = null;
        if ("convert".equals(action)) {
            CurrencyId to = values.parsed(fields.required("to"), fields.path("to"), CurrencyId::new);
            int[] ratio = values.parsed(fields.required("ratio"), fields.path("ratio"), ConfigLoader::ratio);
            if (to != null && ratio != null) {
                policy = new CurrencyDef.Policy(CurrencyDef.Action.CONVERT, to, ratio[0], ratio[1]);
            }
        } else if (action != null) {
            policy = CurrencyDef.Policy.of(CurrencyDef.Action.valueOf(action.toUpperCase()));
        }
        fields.finish();
        return policy;
    }

    /** {@code "1:10"}: one unit becomes ten. */
    private static int[] ratio(String text) {
        String[] parts = text.split(":");
        try {
            if (parts.length == 2) {
                int from = Integer.parseInt(parts[0].strip());
                int to = Integer.parseInt(parts[1].strip());
                if (from > 0 && to > 0) {
                    return new int[] {from, to};
                }
            }
        } catch (NumberFormatException e) {
            // reported below
        }
        throw new IllegalArgumentException("expected a ratio of two positive whole numbers such as \"1:10\", got '" + text + "'");
    }

    /** Conversion targets exist and conversions can't loop; scope references exist. */
    private void checkCurrencies() {
        for (CurrencyDef currency : currencies.values()) {
            String path = "currencies." + currency.id();
            for (CurrencyDef.Policy policy : java.util.Arrays.asList(currency.onOverflow(), currency.onScopeEnd())) {
                if (policy != null && policy.to() != null) {
                    if (!currencies.containsKey(policy.to())) {
                        problems.add(currency.location(), path, "converts to unknown currency " + policy.to());
                    } else if (policy.to().equals(currency.id())) {
                        problems.add(currency.location(), path, "converts to itself");
                    }
                }
            }
            CurrencyDef.Scope scope = currency.scope();
            if (scope.type() == CurrencyDef.ScopeType.POOL && !pityPools.containsKey(new PityPoolId(scope.ref()))) {
                problems.add(currency.location(), path, "scope: unknown pity pool " + scope.ref());
            }
            if (scope.type() == CurrencyDef.ScopeType.BANNER && !banners.containsKey(new BannerId(scope.ref()))) {
                problems.add(currency.location(), path, "scope: unknown banner " + scope.ref());
            }
            if (scope.type() == CurrencyDef.ScopeType.TAG
                    && pityPools.values().stream().noneMatch(pool -> pool.tags().contains(new Tag(scope.ref())))) {
                problems.add(currency.location(), path, "scope: no pity pool has the tag " + scope.ref());
            }
        }
        for (CurrencyDef currency : currencies.values()) {
            List<CurrencyId> chain = new ArrayList<>();
            CurrencyDef current = currency;
            while (current != null && current.onOverflow() != null && current.onOverflow().to() != null) {
                if (chain.contains(current.id())) {
                    problems.add(currency.location(), "currencies." + currency.id(), "overflow conversions loop: "
                            + String.join(" -> ", chain.stream().map(CurrencyId::value).toList()) + " -> " + current.id());
                    break;
                }
                chain.add(current.id());
                current = currencies.get(current.onOverflow().to());
            }
        }
    }

    private static <T> T dateTime(String text, String expected, Function<String, T> parse) {
        try {
            return parse.apply(text);
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException("expected " + expected + ", got '" + text + "'");
        }
    }

    private static List<String> sortedTags(Set<Tag> tags) {
        return tags.stream().map(Tag::value).sorted().toList();
    }

    // ---------------------------------------------------------------- banners

    private void bannerType(YamlNode.Entry entry, String path) {
        BannerTypeId id = parse(entry.key(), entry.keyLocation(), path, BannerTypeId::new);
        Fields fields = Fields.of(entry.value(), path, problems);
        if (id == null || fields == null) {
            return;
        }
        PityPoolId pool = values.parsed(fields.required("pity_pool"), fields.path("pity_pool"), PityPoolId::new);
        Set<Tag> tags = slugs(fields.optional("tags"), fields.path("tags"), Tag::new);
        List<BannerTypeDef.PullCost> cost = new ArrayList<>();
        YamlNode costNode = fields.optional("cost");
        if (costNode != null) {
            List<YamlNode> options = values.list(costNode, fields.path("cost"));
            Set<CurrencyId> seen = new LinkedHashSet<>();
            for (YamlNode option : options == null ? List.<YamlNode>of() : options) {
                Fields optionFields = Fields.of(option, fields.path("cost"), problems);
                if (optionFields == null) {
                    continue;
                }
                CurrencyId currency = values.parsed(optionFields.required("currency"), optionFields.path("currency"), CurrencyId::new);
                Long amount = values.integer(optionFields.required("amount"), optionFields.path("amount"), 1L, 1_000_000_000L);
                optionFields.finish();
                if (currency != null && amount != null) {
                    if (!seen.add(currency)) {
                        problems.add(option.location(), fields.path("cost"), "lists " + currency + " twice");
                    } else {
                        cost.add(new BannerTypeDef.PullCost(currency, amount));
                    }
                }
            }
        }
        List<Integer> pullCounts = BannerTypeDef.DEFAULT_PULL_COUNTS;
        YamlNode countsNode = fields.optional("pull_counts");
        if (countsNode != null) {
            List<YamlNode> counts = values.list(countsNode, fields.path("pull_counts"));
            java.util.TreeSet<Integer> sorted = new java.util.TreeSet<>();
            for (YamlNode count : counts == null ? List.<YamlNode>of() : counts) {
                Integer value = values.integer(count, fields.path("pull_counts"), 1, 100);
                if (value != null && !sorted.add(value)) {
                    problems.add(count.location(), fields.path("pull_counts"), "lists " + value + " twice");
                }
            }
            if (counts != null && counts.isEmpty()) {
                problems.add(countsNode.location(), fields.path("pull_counts"), "must list at least one count");
            }
            pullCounts = List.copyOf(sorted);
        }
        fields.finish();
        if (bannerTypes.containsKey(id)) {
            problems.add(entry.keyLocation(), path, "banner type " + id + " is already defined at " + bannerTypes.get(id).location());
            return;
        }
        if (pool != null) {
            bannerTypes.put(id, new BannerTypeDef(id, pool, tags, cost, pullCounts, entry.keyLocation()));
        }
    }

    private void banner(YamlNode node) {
        Fields fields = Fields.of(node, "banner", problems);
        if (fields == null) {
            return;
        }
        BannerId id = values.parsed(fields.required("id"), "banner.id", BannerId::new);
        String path = id == null ? "banner" : "banner(" + id + ")";
        int before = problems.size();
        Fields base = Fields.of(fields.required("base"), path + ".base", problems);
        BannerTypeId typeId = null;
        Set<Tag> tags = Set.of();
        VersionRef table = null;
        Location tableLocation = fields.location();
        ScheduleTime[] schedule = {null, null};
        if (base != null) {
            typeId = values.parsed(base.required("banner_type"), base.path("banner_type"), BannerTypeId::new);
            tags = slugs(base.optional("tags"), base.path("tags"), Tag::new);
            YamlNode tableNode = base.required("rate_table");
            table = tableNode == null ? null : versionRef(tableNode, base.path("rate_table"));
            if (tableNode != null) {
                tableLocation = tableNode.location();
            }
            YamlNode scheduleNode = base.required("schedule");
            if (scheduleNode != null) {
                schedule = schedule(scheduleNode, base.path("schedule"), true);
            }
            base.finish();
        }
        BannerTypeDef type = null;
        if (typeId != null) {
            type = bannerTypes.get(typeId);
            if (type == null) {
                problems.add(base.location(), base.path("banner_type"), "unknown banner type " + typeId);
            }
        }
        if (table != null) {
            checkBannerTable(table, type, tableLocation, base.path("rate_table"));
        }
        Map<String, BannerDef.Overlay> overlays = new TreeMap<>();
        Fields overlayFields = Fields.of(fields.optional("overlays"), path + ".overlays", problems);
        if (overlayFields != null) {
            for (String region : overlayFields.keys()) {
                String regionPath = overlayFields.path(region);
                if (!region.matches("[a-z][a-z0-9_]{0,31}")) {
                    problems.add(overlayFields.keyLocation(region), regionPath, "not a region code: '" + region + "'");
                }
                Fields overlay = Fields.of(overlayFields.optional(region), regionPath, problems);
                if (overlay == null) {
                    continue;
                }
                YamlNode enabledNode = overlay.optional("enabled");
                Boolean enabled = enabledNode == null ? null : values.bool(enabledNode, overlay.path("enabled"));
                YamlNode scheduleNode = overlay.optional("schedule");
                ScheduleTime[] times = scheduleNode == null ? new ScheduleTime[2]
                        : schedule(scheduleNode, overlay.path("schedule"), false);
                YamlNode tableNode = overlay.optional("rate_table");
                VersionRef overlayTable = tableNode == null ? null : versionRef(tableNode, overlay.path("rate_table"));
                if (overlayTable != null) {
                    checkBannerTable(overlayTable, type, tableNode.location(), overlay.path("rate_table"));
                }
                overlay.finish();
                overlays.put(region, new BannerDef.Overlay(enabled, times[0], times[1], overlayTable));
            }
            overlayFields.finish();
        }
        fields.finish();
        if (id == null || problems.size() > before || type == null || table == null || schedule[0] == null || schedule[1] == null) {
            return;
        }
        BannerDef def = new BannerDef(id, typeId, tags, table, schedule[0], schedule[1], overlays, fields.location());
        for (String region : overlays.keySet()) {
            BannerDef.Effective effective = def.in(region);
            if (effective.start() instanceof ScheduleTime.At(var start) && effective.end() instanceof ScheduleTime.At(var end)
                    && !start.isBefore(end)) {
                problems.add(fields.location(), path + ".overlays." + region, "ends at or before it starts");
            }
        }
        if (def.start() instanceof ScheduleTime.At(var start) && def.end() instanceof ScheduleTime.At(var end) && !start.isBefore(end)
                || def.start() instanceof ScheduleTime.Local(var start2) && def.end() instanceof ScheduleTime.Local(var end2)
                        && !start2.isBefore(end2)) {
            problems.add(fields.location(), path + ".base.schedule", "ends at or before it starts");
        }
        if (banners.containsKey(id)) {
            problems.add(fields.location(), path, "banner " + id + " is already defined at " + banners.get(id).location());
            return;
        }
        banners.put(id, def);
    }

    /** A banner's rate table must exist and use its type's pity pool. */
    private void checkBannerTable(VersionRef ref, @Nullable BannerTypeDef type, Location location, String path) {
        ConfiguredTable table = resolveTable(ref, location, path);
        if (table != null && type != null && !table.table().pityPool().equals(type.pityPool())) {
            problems.add(location, path, "rate table " + ref + " uses pity pool " + table.table().pityPool()
                    + ", but banner type " + type.id() + " uses " + type.pityPool());
        }
    }

    /** {@code { start | start_local, end | end_local }}; in an overlay both are optional. */
    private ScheduleTime[] schedule(YamlNode node, String path, boolean required) {
        ScheduleTime[] result = new ScheduleTime[2];
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return result;
        }
        result[0] = scheduleTime(fields, "start", required);
        result[1] = scheduleTime(fields, "end", required);
        fields.finish();
        return result;
    }

    private @Nullable ScheduleTime scheduleTime(Fields fields, String key, boolean required) {
        String local = key + "_local";
        boolean hasInstant = fields.has(key);
        boolean hasLocal = fields.has(local);
        if (hasInstant && hasLocal) {
            problems.add(fields.location(), fields.path(), "give either '" + key + "' or '" + local + "', not both");
            fields.optional(key);
            fields.optional(local);
            return null;
        }
        if (hasInstant) {
            return values.parsed(fields.optional(key), fields.path(key),
                    text -> new ScheduleTime.At(dateTime(text, "an instant with an offset, e.g. 2027-01-15T02:00:00Z",
                            java.time.OffsetDateTime::parse).toInstant()));
        }
        if (hasLocal) {
            return values.parsed(fields.optional(local), fields.path(local),
                    text -> new ScheduleTime.Local(dateTime(text, "a local date-time, e.g. 2027-01-15T11:00",
                            java.time.LocalDateTime::parse)));
        }
        fields.optional(key);
        fields.optional(local);
        if (required) {
            problems.add(fields.location(), fields.path(), "missing '" + key + "' (an instant with an offset) or '" + local
                    + "' (each region's local time)");
        }
        return null;
    }

    private void pool(RawPool raw) {
        String path = "pools." + raw.id();
        Fields fields = Fields.of(raw.node(), path, problems);
        if (fields == null) {
            return;
        }
        List<YamlNode> entryNodes = values.list(fields.required("items"), fields.path("items"));
        fields.finish();
        if (entryNodes == null) {
            return;
        }
        List<PoolEntry> entries = new ArrayList<>();
        boolean complete = true;
        for (int i = 0; i < entryNodes.size(); i++) {
            String entryPath = path + ".items[" + i + "]";
            YamlNode node = entryNodes.get(i);
            ItemId item;
            int weight = 1;
            if (node instanceof YamlNode.MapNode) {
                Fields entry = Fields.of(node, entryPath, problems);
                item = values.parsed(entry.required("item"), entry.path("item"), ItemId::new);
                Integer parsedWeight = values.integer(entry.optional("weight"), entry.path("weight"), 1, Integer.MAX_VALUE);
                if (parsedWeight != null) {
                    weight = parsedWeight;
                }
                entry.finish();
            } else {
                item = values.parsed(node, entryPath, ItemId::new);
            }
            ItemDef def = item == null ? null : itemDef(item, node.location(), entryPath);
            if (def == null) {
                complete = false;
                continue;
            }
            entries.add(new PoolEntry(item, def.category(), weight));
        }
        if (complete) {
            Pool pool = attempt(fields.location(), path, () -> new Pool(raw.id(), entries));
            if (pool != null) {
                pools.put(raw.id(), pool);
            }
        }
    }

    private @Nullable ConfiguredTable resolveTable(VersionRef ref, Location usedAt, String usedPath) {
        Optional<ConfiguredTable> done = tables.get(ref);
        if (done != null) {
            return done.orElse(null);
        }
        RawDef raw = rawTables.get(ref);
        if (raw == null) {
            problems.add(usedAt, usedPath, "unknown rate_table " + ref);
            return null;
        }
        String key = "rate_table " + ref;
        if (resolving.contains(key)) {
            problems.add(usedAt, usedPath, "reference cycle: " + String.join(" -> ", resolving) + " -> " + key);
            return null;
        }
        resolving.addLast(key);
        try {
            ConfiguredTable table = buildTable(raw);
            tables.put(ref, Optional.ofNullable(table));
            return table;
        } finally {
            resolving.removeLast();
        }
    }

    private @Nullable RewardRuleSet resolveRules(VersionRef ref, Location usedAt, String usedPath) {
        Optional<RewardRuleSet> done = ruleSets.get(ref);
        if (done != null) {
            return done.orElse(null);
        }
        RawDef raw = rawRules.get(ref);
        if (raw == null) {
            problems.add(usedAt, usedPath, "unknown reward_rules " + ref);
            return null;
        }
        String key = "reward_rules " + ref;
        if (resolving.contains(key)) {
            problems.add(usedAt, usedPath, "reference cycle: " + String.join(" -> ", resolving) + " -> " + key);
            return null;
        }
        resolving.addLast(key);
        try {
            RewardRuleSet rules = buildRules(raw);
            ruleSets.put(ref, Optional.ofNullable(rules));
            return rules;
        } finally {
            resolving.removeLast();
        }
    }

    // ---------------------------------------------------------------- rate tables

    private @Nullable ConfiguredTable buildTable(RawDef raw) {
        Fields fields = raw.fields();
        String path = fields.path();
        int before = problems.size();

        PityPoolId pityPoolId = values.parsed(fields.required("pity_pool"), fields.path("pity_pool"), PityPoolId::new);
        PityPoolDef pityPool = null;
        if (pityPoolId != null) {
            pityPool = pityPools.get(pityPoolId);
            if (pityPool == null) {
                problems.add(fields.location(), fields.path("pity_pool"), "unknown pity pool " + pityPoolId);
            }
        }
        YamlNode scale = fields.optional("weight_scale");
        Integer weightScale = values.integer(scale, fields.path("weight_scale"), 1, Integer.MAX_VALUE);
        if (weightScale != null && weightScale != Ppm.SCALE) {
            problems.add(scale.location(), fields.path("weight_scale"), "only 1_000_000 (parts per million) is supported");
        }

        RewardRuleSet rules = null;
        YamlNode rulesNode = fields.optional("reward_rules");
        if (rulesNode != null) {
            VersionRef rulesRef = versionRef(rulesNode, fields.path("reward_rules"));
            if (rulesRef != null) {
                rules = resolveRules(rulesRef, rulesNode.location(), fields.path("reward_rules"));
            }
        }

        String longRunText = values.choice(fields.optional("long_run_rates"), fields.path("long_run_rates"),
                List.of("exact", "simulated"));
        LongRunRates longRunRates = "simulated".equals(longRunText) ? LongRunRates.SIMULATED : LongRunRates.EXACT;

        Fields distributions = Fields.of(fields.required("distribution"), fields.path("distribution"), problems);
        List<YamlNode> tierNodes = values.list(fields.required("tiers"), fields.path("tiers"));
        List<Tier> tiers = new ArrayList<>();
        Map<Integer, Location> tierLocations = new LinkedHashMap<>();
        if (tierNodes != null) {
            for (int i = 0; i < tierNodes.size(); i++) {
                Tier tier = tier(tierNodes.get(i), path + ".tiers[" + i + "]", distributions);
                if (tier != null) {
                    tiers.add(tier);
                    tierLocations.put(tier.rarity(), tierNodes.get(i).location());
                }
            }
        }
        if (distributions != null) {
            distributions.finish();
        }
        fields.finish();
        if (problems.size() > before || pityPool == null || tierNodes == null || tiers.size() != tierNodes.size()) {
            return null;
        }

        RateTable table;
        try {
            table = new RateTable(new RateTableId(raw.ref().id()), raw.ref().version(), pityPool.id(),
                    pityPool.counters(), tiers);
        } catch (InvalidRateTableException e) {
            for (String problem : e.problems()) {
                Matcher matcher = TIER_PROBLEM.matcher(problem);
                Location location = matcher.find()
                        ? tierLocations.getOrDefault(Integer.parseInt(matcher.group(1)), fields.location())
                        : fields.location();
                problems.add(location, path, problem);
            }
            return null;
        } catch (IllegalArgumentException e) {
            problems.add(fields.location(), path, e.getMessage());
            return null;
        }
        for (Tier tier : table.tiers()) {
            Map<Integer, List<ItemId>> wrong = new TreeMap<>();
            for (ItemId item : itemsOf(tier.distribution())) {
                ItemDef def = items.get(item);
                if (def != null && def.rarity() != tier.rarity()) {
                    wrong.computeIfAbsent(def.rarity(), key -> new ArrayList<>()).add(item);
                }
            }
            wrong.forEach((rarity, list) -> problems.add(tierLocations.get(tier.rarity()),
                    path + ".distribution." + tier.rarity(),
                    itemList(list) + " rarity " + rarity + ", but " + (list.size() == 1 ? "is" : "are") + " in tier " + tier.rarity()));
        }
        return new ConfiguredTable(table, rules, longRunRates, ContentHash.of(table, rules, longRunRates), fields.location());
    }

    private @Nullable Tier tier(YamlNode node, String path, @Nullable Fields distributions) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        Integer rarity = values.integer(fields.required("rarity"), fields.path("rarity"), 0, MAX_RARITY);
        TierBase base = null;
        YamlNode baseNode = fields.required("base");
        if (baseNode instanceof YamlNode.ScalarNode scalar && "remainder".equals(scalar.value())) {
            base = TierBase.REMAINDER;
        } else if (baseNode != null) {
            Integer ppm = values.integer(baseNode, fields.path("base"), 0, Ppm.SCALE);
            base = ppm == null ? null : TierBase.fixed(ppm);
        }
        YamlNode pityNode = fields.optional("pity");
        PityRule pity = pityNode == null ? null : pity(pityNode, fields.path("pity"));
        Set<CounterKey> resets = slugs(fields.optional("resets"), fields.path("resets"), CounterKey::new);
        fields.finish();
        if (rarity == null || distributions == null) {
            return null;
        }
        YamlNode distributionNode = distributions.optional(String.valueOf(rarity));
        if (distributionNode == null) {
            problems.add(distributions.location(), distributions.path(), "no distribution for tier " + rarity);
            return null;
        }
        Distribution distribution = distribution(distributionNode, distributions.path(String.valueOf(rarity)), true);
        if (base == null || distribution == null || (pityNode != null && pity == null)) {
            return null;
        }
        TierBase finalBase = base;
        return attempt(node.location(), path, () -> new Tier(rarity, finalBase, pity, resets, distribution));
    }

    private @Nullable PityRule pity(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        CounterKey counter = values.parsed(fields.required("counter"), fields.path("counter"), CounterKey::new);
        YamlNode hardNode = fields.optional("hard");
        Integer hard = values.integer(hardNode, fields.path("hard"), 1, Ppm.SCALE);
        YamlNode curveNode = fields.optional("curve");
        PityCurve curve = curveNode == null ? new PityCurve.None() : curve(curveNode, fields.path("curve"));
        fields.finish();
        if (counter == null || curve == null || (hardNode != null && hard == null)) {
            return null;
        }
        return attempt(node.location(), path, () -> new PityRule(counter, hard, curve));
    }

    private @Nullable PityCurve curve(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        String type = values.choice(fields.required("type"), fields.path("type"), List.of("none", "linear", "table"));
        PityCurve curve = null;
        if ("none".equals(type)) {
            curve = new PityCurve.None();
        } else if ("linear".equals(type)) {
            Integer start = values.integer(fields.required("start"), fields.path("start"), 1, Ppm.SCALE);
            Integer step = values.integer(fields.required("step"), fields.path("step"), 1, Ppm.SCALE);
            if (start != null && step != null) {
                curve = attempt(node.location(), path, () -> new PityCurve.Linear(start, new Ppm(step)));
            }
        } else if ("table".equals(type)) {
            Fields rates = Fields.of(fields.required("rates"), fields.path("rates"), problems);
            if (rates != null) {
                TreeMap<Integer, Ppm> map = new TreeMap<>();
                boolean complete = true;
                for (String key : rates.keys()) {
                    Integer pull = values.integer(new YamlNode.ScalarNode(rates.keyLocation(key), key),
                            rates.path(key), 1, Ppm.SCALE);
                    Integer ppm = values.integer(rates.optional(key), rates.path(key), 0, Ppm.SCALE);
                    if (pull == null || ppm == null) {
                        complete = false;
                    } else {
                        map.put(pull, new Ppm(ppm));
                    }
                }
                rates.finish();
                if (complete) {
                    curve = attempt(node.location(), path, () -> new PityCurve.Table(map));
                }
            }
        }
        fields.finish();
        return curve;
    }

    private @Nullable Distribution distribution(YamlNode node, String path, boolean strategyRequired) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        YamlNode strategyNode = strategyRequired ? fields.required("strategy") : fields.optional("strategy");
        // the inner distribution of `targeted` is always rate_up, so its strategy may be left out
        String strategy = strategyNode == null && !strategyRequired ? "rate_up"
                : values.choice(strategyNode, fields.path("strategy"), List.of("uniform", "split", "rate_up", "targeted"));
        if (strategy == null) {
            fields.finish();
            return null;
        }
        Distribution distribution = switch (strategy) {
            case "uniform" -> {
                List<WeightedPool> weighted = poolChoice(fields);
                yield weighted == null ? null : attempt(node.location(), path, () -> new Distribution.Uniform(weighted));
            }
            case "rate_up" -> rateUp(fields, node.location());
            case "targeted" -> targeted(fields, node.location());
            case "split" -> split(fields, node.location());
            default -> null;
        };
        fields.finish();
        return distribution;
    }

    private Distribution.@Nullable RateUp rateUp(Fields fields, Location location) {
        Integer share = values.integer(fields.required("featured_share"), fields.path("featured_share"), 1, Ppm.SCALE);
        YamlNode guaranteeNode = fields.optional("guarantee");
        Guarantee guarantee = guaranteeNode == null ? null : guarantee(guaranteeNode, fields.path("guarantee"));
        List<FeaturedItem> featured = featured(fields.required("featured"), fields.path("featured"));
        YamlNode offRateNode = fields.optional("off_rate");
        OffRate offRate = offRateNode == null ? null : offRate(offRateNode, fields.path("off_rate"));
        if (share == null || featured == null || (guaranteeNode != null && guarantee == null)
                || (offRateNode != null && offRate == null)) {
            return null;
        }
        return attempt(location, fields.path(), () -> new Distribution.RateUp(new Ppm(share), guarantee, featured, offRate));
    }

    private Distribution.@Nullable Targeted targeted(Fields fields, Location location) {
        Fields points = Fields.of(fields.required("points"), fields.path("points"), problems);
        CounterKey counter = null;
        Integer toGuarantee = null;
        if (points != null) {
            counter = values.parsed(points.required("counter"), points.path("counter"), CounterKey::new);
            toGuarantee = values.integer(points.required("to_guarantee"), points.path("to_guarantee"), 1, Integer.MAX_VALUE);
            points.finish();
        }
        YamlNode innerNode = fields.required("inner");
        Distribution inner = innerNode == null ? null : distribution(innerNode, fields.path("inner"), false);
        if (inner != null && !(inner instanceof Distribution.RateUp)) {
            problems.add(innerNode.location(), fields.path("inner"), "the inner distribution of 'targeted' must be rate_up");
            return null;
        }
        if (counter == null || toGuarantee == null || inner == null) {
            return null;
        }
        CounterKey finalCounter = counter;
        int finalToGuarantee = toGuarantee;
        return attempt(location, fields.path(),
                () -> new Distribution.Targeted((Distribution.RateUp) inner, finalCounter, finalToGuarantee));
    }

    private Distribution.@Nullable Split split(Fields fields, Location location) {
        YamlNode prioritizedNode = fields.optional("prioritized");
        Boolean prioritized = prioritizedNode == null ? Boolean.FALSE : values.bool(prioritizedNode, fields.path("prioritized"));
        List<YamlNode> branchNodes = values.list(fields.required("branches"), fields.path("branches"));
        if (branchNodes == null || prioritized == null) {
            return null;
        }
        List<Branch> branches = new ArrayList<>();
        for (int i = 0; i < branchNodes.size(); i++) {
            Branch branch = branch(branchNodes.get(i), fields.path("branches") + "[" + i + "]");
            if (branch == null) {
                return null;
            }
            branches.add(branch);
        }
        return attempt(location, fields.path(), () -> new Distribution.Split(branches, prioritized));
    }

    private @Nullable Branch branch(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        BranchId id = values.parsed(fields.required("id"), fields.path("id"), BranchId::new);
        Integer share = values.integer(fields.required("share"), fields.path("share"), 1, Ppm.SCALE);
        YamlNode guaranteeNode = fields.optional("guarantee");
        Guarantee guarantee = guaranteeNode == null ? null : guarantee(guaranteeNode, fields.path("guarantee"));
        YamlNode categoriesNode = fields.optional("categories");
        Set<CategoryId> allowed = slugs(categoriesNode, fields.path("categories"), CategoryId::new);
        for (CategoryId category : allowed) {
            if (!categories.containsKey(category)) {
                problems.add(categoriesNode.location(), fields.path("categories"), "unknown category " + category);
            }
        }
        YamlNode thenNode = fields.required("then");
        Distribution then = thenNode == null ? null : distribution(thenNode, fields.path("then"), true);
        fields.finish();
        if (id == null || share == null || then == null || (guaranteeNode != null && guarantee == null)) {
            return null;
        }
        if (categoriesNode != null) {
            Map<String, List<ItemId>> wrong = new TreeMap<>();
            for (ItemId item : itemsOf(then)) {
                ItemDef def = items.get(item);
                if (def != null && !allowed.contains(def.category())) {
                    wrong.computeIfAbsent(def.category().value(), key -> new ArrayList<>()).add(item);
                }
            }
            wrong.forEach((category, list) -> problems.add(thenNode.location(), fields.path("then"),
                    itemList(list) + " in category " + category + ", but branch '" + id + "' is for "
                            + allowed.stream().map(CategoryId::value).sorted().toList()));
        }
        return attempt(node.location(), path, () -> new Branch(id, new Ppm(share), guarantee, then));
    }

    private @Nullable Guarantee guarantee(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        CounterKey counter = values.parsed(fields.required("counter"), fields.path("counter"), CounterKey::new);
        Integer afterLosses = values.integer(fields.required("after_losses"), fields.path("after_losses"), 1, Integer.MAX_VALUE);
        fields.finish();
        if (counter == null || afterLosses == null) {
            return null;
        }
        return new Guarantee(counter, afterLosses);
    }

    private @Nullable List<FeaturedItem> featured(@Nullable YamlNode node, String path) {
        List<YamlNode> entries = values.list(node, path);
        if (entries == null) {
            return null;
        }
        List<FeaturedItem> featured = new ArrayList<>();
        boolean complete = true;
        for (int i = 0; i < entries.size(); i++) {
            String entryPath = path + "[" + i + "]";
            YamlNode entry = entries.get(i);
            ItemId item;
            int weight = 1;
            if (entry instanceof YamlNode.MapNode) {
                Fields fields = Fields.of(entry, entryPath, problems);
                item = values.parsed(fields.required("item"), fields.path("item"), ItemId::new);
                Integer parsedWeight = values.integer(fields.optional("weight"), fields.path("weight"), 1, Integer.MAX_VALUE);
                if (parsedWeight != null) {
                    weight = parsedWeight;
                }
                fields.finish();
            } else {
                item = values.parsed(entry, entryPath, ItemId::new);
            }
            ItemDef def = item == null ? null : itemDef(item, entry.location(), entryPath);
            if (def == null) {
                complete = false;
            } else {
                featured.add(new FeaturedItem(item, def.category(), weight));
            }
        }
        return complete ? featured : null;
    }

    private @Nullable OffRate offRate(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        YamlNode excludeNode = fields.optional("exclude_featured");
        Boolean exclude = excludeNode == null ? Boolean.TRUE : values.bool(excludeNode, fields.path("exclude_featured"));
        List<WeightedPool> weighted;
        if (fields.has("ref")) {
            fields.optional("ref");
            Pool pool = poolRef(node, path);
            weighted = pool == null ? null : List.of(WeightedPool.of(pool));
        } else {
            weighted = weightedPools(fields.required("pools"), fields.path("pools"));
        }
        fields.finish();
        if (weighted == null || exclude == null) {
            return null;
        }
        return attempt(node.location(), path, () -> new OffRate(weighted, exclude));
    }

    /** {@code pool: { ref: x }} for one pool, or {@code pools: [ { pool: x, weight: 3 } ]}. */
    private @Nullable List<WeightedPool> poolChoice(Fields fields) {
        boolean one = fields.has("pool");
        boolean many = fields.has("pools");
        if (one == many) {
            problems.add(fields.location(), fields.path(), "give either 'pool' or 'pools'");
            fields.optional("pool");
            fields.optional("pools");
            return null;
        }
        if (one) {
            YamlNode node = fields.optional("pool");
            Pool pool = poolRef(node, fields.path("pool"));
            return pool == null ? null : List.of(WeightedPool.of(pool));
        }
        return weightedPools(fields.optional("pools"), fields.path("pools"));
    }

    private @Nullable List<WeightedPool> weightedPools(@Nullable YamlNode node, String path) {
        List<YamlNode> entries = values.list(node, path);
        if (entries == null) {
            return null;
        }
        List<WeightedPool> weighted = new ArrayList<>();
        boolean complete = true;
        for (int i = 0; i < entries.size(); i++) {
            Fields fields = Fields.of(entries.get(i), path + "[" + i + "]", problems);
            if (fields == null) {
                complete = false;
                continue;
            }
            YamlNode poolNode = fields.required("pool");
            Pool pool = poolNode == null ? null : poolRef(poolNode, fields.path("pool"));
            YamlNode weightNode = fields.optional("weight");
            Integer weight = weightNode == null ? Integer.valueOf(1)
                    : values.integer(weightNode, fields.path("weight"), 1, Integer.MAX_VALUE);
            fields.finish();
            if (pool == null || weight == null) {
                complete = false;
            } else {
                weighted.add(new WeightedPool(pool, weight));
            }
        }
        return complete ? weighted : null;
    }

    /** A pool by {@code { ref: id }} or a plain {@code id}. */
    private @Nullable Pool poolRef(@Nullable YamlNode node, String path) {
        String id = reference(node, path);
        if (id == null) {
            return null;
        }
        PoolId poolId;
        try {
            poolId = new PoolId(id);
        } catch (IllegalArgumentException e) {
            problems.add(node.location(), path, e.getMessage());
            return null;
        }
        Pool pool = pools.get(poolId);
        if (pool == null && !knownPoolIds.contains(poolId)) {
            problems.add(node.location(), path, "unknown pool " + poolId);
        }
        return pool;
    }

    // ---------------------------------------------------------------- reward rules

    private @Nullable RewardRuleSet buildRules(RawDef raw) {
        Fields fields = raw.fields();
        int before = problems.size();
        YamlNode depthNode = fields.optional("max_roll_depth");
        Integer maxDepth = depthNode == null ? Integer.valueOf(RewardRuleSet.DEFAULT_MAX_ROLL_DEPTH)
                : values.integer(depthNode, fields.path("max_roll_depth"), 0, 10);
        List<YamlNode> groupNodes = values.list(fields.required("groups"), fields.path("groups"));
        List<RuleGroup> groups = new ArrayList<>();
        if (groupNodes != null) {
            for (int i = 0; i < groupNodes.size(); i++) {
                RuleGroup group = group(groupNodes.get(i), fields.path("groups") + "[" + i + "]");
                if (group != null) {
                    groups.add(group);
                }
            }
        }
        fields.finish();
        if (problems.size() > before || maxDepth == null || groupNodes == null) {
            return null;
        }
        return attempt(fields.location(), fields.path(),
                () -> new RewardRuleSet(new RuleSetId(raw.ref().id()), raw.ref().version(), groups, maxDepth));
    }

    private @Nullable RuleGroup group(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        String id = values.text(fields.required("id"), fields.path("id"));
        String match = values.choice(fields.required("match"), fields.path("match"), List.of("all", "first"));
        List<YamlNode> ruleNodes = values.list(fields.required("rules"), fields.path("rules"));
        fields.finish();
        if (id == null || match == null || ruleNodes == null) {
            return null;
        }
        List<Rule> rules = new ArrayList<>();
        for (int i = 0; i < ruleNodes.size(); i++) {
            Rule rule = rule(ruleNodes.get(i), path + ".rules[" + i + "]");
            if (rule == null) {
                return null;
            }
            rules.add(rule);
        }
        RuleGroup.Match mode = match.equals("all") ? RuleGroup.Match.ALL : RuleGroup.Match.FIRST;
        return attempt(node.location(), path, () -> new RuleGroup(id, mode, rules));
    }

    private @Nullable Rule rule(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        YamlNode whenNode = fields.optional("when");
        Condition when = whenNode == null ? Condition.always() : condition(whenNode, fields.path("when"));
        List<Action> actions = new ArrayList<>();
        boolean complete = true;
        YamlNode grantNode = fields.optional("grant");
        if (grantNode != null) {
            List<YamlNode> grants = grantNode instanceof YamlNode.ListNode list ? list.items() : List.of(grantNode);
            for (int i = 0; i < grants.size(); i++) {
                Action grant = grant(grants.get(i), grantNode instanceof YamlNode.ListNode
                        ? fields.path("grant") + "[" + i + "]" : fields.path("grant"));
                if (grant == null) {
                    complete = false;
                } else {
                    actions.add(grant);
                }
            }
        }
        YamlNode rollNode = fields.optional("roll");
        if (rollNode != null) {
            Action roll = roll(rollNode, fields.path("roll"));
            if (roll == null) {
                complete = false;
            } else {
                actions.add(roll);
            }
        }
        fields.finish();
        if (grantNode == null && rollNode == null) {
            problems.add(node.location(), path, "a rule needs 'grant' or 'roll'");
            return null;
        }
        if (when == null || !complete) {
            return null;
        }
        return attempt(node.location(), path, () -> new Rule(when, actions));
    }

    private @Nullable Action grant(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        Action action = null;
        if (fields.has("currency") == fields.has("item")) {
            problems.add(node.location(), path, "a grant needs either 'currency' or 'item'");
            fields.optional("currency");
            fields.optional("item");
            fields.optional("amount");
            fields.optional("count");
        } else if (fields.has("currency")) {
            CurrencyId currency = values.parsed(fields.optional("currency"), fields.path("currency"), CurrencyId::new);
            Long amount = values.integer(fields.required("amount"), fields.path("amount"), 1L, Long.MAX_VALUE);
            if (currency != null && amount != null) {
                action = new Action.GrantCurrency(currency, new Amount(amount));
            }
        } else {
            YamlNode itemNode = fields.optional("item");
            ItemId item = values.parsed(itemNode, fields.path("item"), ItemId::new);
            YamlNode countNode = fields.optional("count");
            Integer count = countNode == null ? Integer.valueOf(1) : values.integer(countNode, fields.path("count"), 1, Integer.MAX_VALUE);
            if (item != null && itemDef(item, itemNode.location(), fields.path("item")) != null && count != null) {
                action = new Action.GrantItem(item, count);
            }
        }
        fields.finish();
        return action;
    }

    private @Nullable Action roll(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        YamlNode tableNode = fields.required("table");
        fields.finish();
        VersionRef ref = tableNode == null ? null : versionRef(tableNode, fields.path("table"));
        if (ref == null) {
            return null;
        }
        ConfiguredTable table = resolveTable(ref, tableNode.location(), fields.path("table"));
        return table == null ? null : new Action.Roll(table.table(), table.rules());
    }

    private @Nullable Condition condition(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        List<String> keys = fields.keys();
        if (keys.isEmpty()) {
            problems.add(node.location(), path, "empty condition; leave out 'when' to always apply");
            return null;
        }
        List<Condition> conditions = new ArrayList<>();
        boolean complete = true;
        for (String key : keys) {
            YamlNode value = fields.optional(key);
            String keyPath = fields.path(key);
            Condition condition = value == null ? null : switch (key) {
                case "banner_tag" -> mapped(values.parsed(value, keyPath, Tag::new), Condition.BannerTag::new);
                case "item_tag" -> mapped(values.parsed(value, keyPath, Tag::new), Condition.ItemTag::new);
                case "category" -> {
                    CategoryId category = values.parsed(value, keyPath, CategoryId::new);
                    if (category != null && !categories.containsKey(category)) {
                        problems.add(value.location(), keyPath, "unknown category " + category);
                        yield null;
                    }
                    yield mapped(category, Condition.Category::new);
                }
                case "item" -> {
                    ItemId item = values.parsed(value, keyPath, ItemId::new);
                    yield item == null || itemDef(item, value.location(), keyPath) == null ? null : new Condition.Item(item);
                }
                case "rarity" -> rarity(value, keyPath);
                case "featured" -> mapped(values.bool(value, keyPath),
                        yes -> yes ? new Condition.Featured() : new Condition.Not(new Condition.Featured()));
                case "guarantee_used" -> mapped(values.bool(value, keyPath),
                        yes -> yes ? new Condition.GuaranteeUsed() : new Condition.Not(new Condition.GuaranteeUsed()));
                case "pity_triggered" -> pityTriggered(value, keyPath);
                case "funded_by" -> fundedBy(value, keyPath);
                case "all" -> mapped(conditionList(value, keyPath), Condition.All::new);
                case "any" -> {
                    List<Condition> list = conditionList(value, keyPath);
                    yield list == null ? null : attempt(value.location(), keyPath, () -> new Condition.Any(list));
                }
                case "not" -> mapped(condition(value, keyPath), Condition.Not::new);
                default -> {
                    problems.add(fields.keyLocation(key), path, "unknown condition '" + key + "'");
                    yield null;
                }
            };
            if (condition == null) {
                complete = false;
            } else {
                conditions.add(condition);
            }
        }
        if (!complete) {
            return null;
        }
        return conditions.size() == 1 ? conditions.getFirst() : new Condition.All(conditions);
    }

    private @Nullable List<Condition> conditionList(YamlNode node, String path) {
        List<YamlNode> nodes = values.list(node, path);
        if (nodes == null) {
            return null;
        }
        List<Condition> conditions = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            Condition condition = condition(nodes.get(i), path + "[" + i + "]");
            if (condition == null) {
                return null;
            }
            conditions.add(condition);
        }
        return conditions;
    }

    private @Nullable Condition rarity(YamlNode node, String path) {
        if (node instanceof YamlNode.MapNode) {
            Fields fields = Fields.of(node, path, problems);
            Integer min = values.integer(fields.optional("min"), fields.path("min"), 0, MAX_RARITY);
            YamlNode maxNode = fields.optional("max");
            Integer max = maxNode == null ? Integer.valueOf(Integer.MAX_VALUE) : values.integer(maxNode, fields.path("max"), 0, MAX_RARITY);
            fields.finish();
            if (max == null) {
                return null;
            }
            int finalMin = min == null ? 0 : min;
            return attempt(node.location(), path, () -> new Condition.Rarity(finalMin, max));
        }
        Integer rarity = values.integer(node, path, 0, MAX_RARITY);
        return rarity == null ? null : Condition.Rarity.exactly(rarity);
    }

    private @Nullable Condition pityTriggered(YamlNode node, String path) {
        List<YamlNode> nodes = node instanceof YamlNode.ListNode list ? list.items() : List.of(node);
        Set<PityTrigger> triggers = new LinkedHashSet<>();
        for (YamlNode item : nodes) {
            String trigger = values.choice(item, path, List.of("none", "soft", "hard"));
            if (trigger == null) {
                return null;
            }
            triggers.add(PityTrigger.valueOf(trigger.toUpperCase()));
        }
        return attempt(node.location(), path, () -> new Condition.PityTriggered(triggers));
    }

    private @Nullable Condition fundedBy(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        if (fields.has("any_of") == fields.has("all_of")) {
            problems.add(node.location(), path, "give either 'any_of' or 'all_of'");
            fields.optional("any_of");
            fields.optional("all_of");
            fields.finish();
            return null;
        }
        boolean any = fields.has("any_of");
        String key = any ? "any_of" : "all_of";
        YamlNode sourcesNode = fields.optional(key);
        Set<FundingSource> sources = slugs(sourcesNode, fields.path(key), FundingSource::new);
        fields.finish();
        return attempt(node.location(), path, () -> new Condition.FundedBy(sources,
                any ? Condition.FundedBy.Match.ANY_OF : Condition.FundedBy.Match.ALL_OF));
    }

    // ---------------------------------------------------------------- helpers

    private void forEachEntry(@Nullable YamlNode node, String section, java.util.function.BiConsumer<YamlNode.Entry, String> action) {
        if (node == null) {
            return;
        }
        if (!(node instanceof YamlNode.MapNode map)) {
            problems.add(node.location(), section, "expected a mapping of IDs to definitions");
            return;
        }
        for (YamlNode.Entry entry : map.entries().values()) {
            action.accept(entry, section + "." + entry.key());
        }
    }

    private @Nullable ItemDef itemDef(ItemId item, Location location, String path) {
        ItemDef def = items.get(item);
        if (def == null) {
            problems.add(location, path, "unknown item " + item);
        }
        return def;
    }

    /** {@code { ref: id }} or a plain {@code id}. */
    private @Nullable String reference(@Nullable YamlNode node, String path) {
        if (node instanceof YamlNode.MapNode) {
            Fields fields = Fields.of(node, path, problems);
            String id = values.text(fields.required("ref"), fields.path("ref"));
            fields.finish();
            return id;
        }
        return values.text(node, path);
    }

    private @Nullable VersionRef versionRef(YamlNode node, String path) {
        Fields fields = Fields.of(node, path, problems);
        if (fields == null) {
            return null;
        }
        String id = values.text(fields.required("id"), fields.path("id"));
        Integer version = values.integer(fields.required("version"), fields.path("version"), 1, Integer.MAX_VALUE);
        fields.finish();
        return id == null || version == null ? null : new VersionRef(id, version);
    }

    private <T> Set<T> slugs(@Nullable YamlNode node, String path, Function<String, T> parse) {
        Set<T> result = new LinkedHashSet<>();
        List<YamlNode> nodes = values.list(node, path);
        if (nodes == null) {
            return result;
        }
        for (int i = 0; i < nodes.size(); i++) {
            T value = values.parsed(nodes.get(i), path + "[" + i + "]", parse);
            if (value != null && !result.add(value)) {
                problems.add(nodes.get(i).location(), path, value + " is listed more than once");
            }
        }
        return result;
    }

    private <T> @Nullable T parse(String text, Location location, String path, Function<String, T> parse) {
        try {
            return parse.apply(text);
        } catch (IllegalArgumentException e) {
            problems.add(location, path, e.getMessage());
            return null;
        }
    }

    private <T> @Nullable T attempt(Location location, String path, Supplier<T> build) {
        try {
            return build.get();
        } catch (IllegalArgumentException e) {
            problems.add(location, path, e.getMessage());
            return null;
        }
    }

    private static String itemList(List<ItemId> items) {
        String names = String.join(", ", items.stream().map(ItemId::value).toList());
        return items.size() == 1 ? "item " + names + " is" : "items " + names + " are";
    }

    private static <A, B> @Nullable B mapped(@Nullable A value, Function<A, B> map) {
        return value == null ? null : map.apply(value);
    }

    /** Every item a distribution can give: featured items and the entries of every pool it uses. */
    static Set<ItemId> itemsOf(Distribution distribution) {
        Set<ItemId> result = new LinkedHashSet<>();
        switch (distribution) {
            case Distribution.Uniform uniform -> uniform.pools().forEach(p -> p.pool().entries().forEach(e -> result.add(e.item())));
            case Distribution.Split split -> split.branches().forEach(b -> result.addAll(itemsOf(b.then())));
            case Distribution.RateUp rateUp -> {
                result.addAll(rateUp.featuredItems());
                if (rateUp.offRate() != null) {
                    rateUp.offRate().pools().forEach(p -> p.pool().entries().forEach(e -> result.add(e.item())));
                }
            }
            case Distribution.Targeted targeted -> result.addAll(itemsOf(targeted.inner()));
        }
        return result;
    }
}
