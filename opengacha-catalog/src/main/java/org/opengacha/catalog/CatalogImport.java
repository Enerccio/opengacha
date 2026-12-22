package org.opengacha.catalog;

import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.Actor;
import static org.opengacha.persistence.jooq.Tables.BANNER;
import static org.opengacha.persistence.jooq.Tables.BANNER_OVERLAY;
import static org.opengacha.persistence.jooq.Tables.BANNER_TYPE;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULE;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULES_VERSION;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULE_GRANT;
import static org.opengacha.persistence.jooq.Tables.BANNER_TYPE_COST;
import static org.opengacha.persistence.jooq.Tables.BANNER_TYPE_PRICING;
import static org.opengacha.persistence.jooq.Tables.CAMPAIGN;
import static org.opengacha.persistence.jooq.Tables.CATALOG_DOCUMENT;
import static org.opengacha.persistence.jooq.Tables.CATEGORY;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE_CHANGE;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE_RULE;
import static org.opengacha.persistence.jooq.Tables.CURRENCY;
import static org.opengacha.persistence.jooq.Tables.ITEM;
import static org.opengacha.persistence.jooq.Tables.PITY_POOL;
import static org.opengacha.persistence.jooq.Tables.RATE_TABLE_VERSION;
import static org.opengacha.persistence.jooq.Tables.REGION;
import static org.opengacha.persistence.jooq.Tables.SHOP_OFFER;
import static org.opengacha.persistence.jooq.Tables.SHOP_VERSION;
import static org.opengacha.persistence.jooq.Tables.STORE_PRODUCT;
import static org.opengacha.persistence.jooq.Tables.STORE_PRODUCTS_VERSION;
import static org.opengacha.persistence.jooq.Tables.STORE_PRODUCT_GRANT;
import static org.opengacha.persistence.jooq.Tables.STORE_PRODUCT_LISTING;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.opengacha.audit.Events;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.Tag;
import org.opengacha.config.BannerDef;
import org.opengacha.config.BannerTypeDef;
import org.opengacha.config.AcquisitionRulesDef;
import org.opengacha.config.BundleChecks;
import org.opengacha.config.CampaignDef;
import org.opengacha.config.GrantSourceDef;
import org.opengacha.config.CategoryDef;
import org.opengacha.config.CurrencyDef;
import org.opengacha.config.ConfigWriter;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.ItemDef;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.LongRunRates;
import org.opengacha.config.PityPoolDef;
import org.opengacha.config.ShopDef;
import org.opengacha.config.StoreProductsDef;
import org.opengacha.config.VersionedDocument;
import org.opengacha.config.VersionRef;
import org.opengacha.simulator.ExactAnalysis;
import org.opengacha.simulator.StateBound;
import org.opengacha.simulator.StateLimitException;
import org.opengacha.persistence.jooq.tables.records.BannerRecord;
import org.opengacha.persistence.jooq.tables.records.BannerTypeRecord;
import org.opengacha.persistence.jooq.tables.records.CampaignRecord;
import org.opengacha.persistence.jooq.tables.records.CatalogDocumentRecord;
import org.opengacha.persistence.jooq.tables.records.CategoryRecord;
import org.opengacha.persistence.jooq.tables.records.CurrencyRecord;
import org.opengacha.persistence.jooq.tables.records.GrantSourceRecord;
import org.opengacha.persistence.jooq.tables.records.ItemRecord;
import org.opengacha.persistence.jooq.tables.records.PityPoolRecord;
import org.opengacha.persistence.jooq.tables.records.RateTableVersionRecord;
import org.opengacha.persistence.jooq.tables.records.ShopVersionRecord;

/**
 * Stores a configuration bundle (design §14.5): the complete set of configuration files, loaded
 * and validated by {@code ConfigLoader}.
 *
 * <ul>
 *   <li>Categories and items are created or updated. Ones the bundle no longer has are deprecated,
 *       never deleted; an item's category and rarity can never change.
 *   <li>Pity pools can gain tags and counters, never lose them. Banner types never change.
 *   <li>Rate tables, banners, shop versions, price catalogs and jurisdiction policies become drafts. Re-importing an unchanged one changes nothing;
 *       a changed draft or approved one is replaced and is a draft again; a changed published one is
 *       refused: publish a new version instead.
 * </ul>
 *
 * Everything that is refused is reported together, and nothing is stored.
 */
public final class CatalogImport {

    private final Clock clock;
    private final long maxExactStates;

    public CatalogImport(Clock clock) {
        this(clock, ExactAnalysis.DEFAULT_MAX_STATES);
    }

    /**
     * @param maxExactStates the most pity states a rate table with exact long-run rates may have
     *     (see {@link StateBound}); tables over it are refused unless they ask for simulated rates
     */
    public CatalogImport(Clock clock, long maxExactStates) {
        this.clock = clock;
        this.maxExactStates = maxExactStates;
    }

    /** @throws org.opengacha.common.error.DomainException a conflict listing everything refused */
    public ImportReport importConfig(DSLContext dsl, LoadedConfig config, Actor actor) {
        Run run = new Run(dsl, config, actor, Db.now(clock), maxExactStates);
        if (!config.onlyCampaigns()) {
            BundleChecks.check(config).forEach(problem -> run.problems.add(problem.toString()));
            run.categories();
            run.items();
            run.pityPools();
            run.bannerTypes();
            run.currencies();
            run.pricing();
            run.acquisitionRules();
            run.grantSources();
            run.rateTables();
            run.banners();
            run.shops();
            run.storeProducts();
            run.document(config.priceCatalog());
            run.document(config.jurisdictionPolicies());
            run.document(config.dropTypes());
        }
        config.campaigns().forEach(run::campaign);
        if (!run.problems.isEmpty()) {
            throw Db.conflict("The configuration cannot be imported", run.problems);
        }
        if (!run.created.isEmpty() || !run.updated.isEmpty() || !run.deprecated.isEmpty()) {
            Events.of(clock, "catalog_imported").audit(actor).with("created", run.created).with("updated", run.updated)
                    .with("deprecated", run.deprecated).record(dsl);
        }
        return new ImportReport(run.created, run.updated, run.unchanged, run.deprecated);
    }

    private static final class Run {
        final DSLContext dsl;
        final LoadedConfig config;
        final Actor actor;
        final OffsetDateTime now;
        final List<String> problems = new ArrayList<>();
        final List<String> created = new ArrayList<>();
        final List<String> updated = new ArrayList<>();
        final List<String> unchanged = new ArrayList<>();
        final List<String> deprecated = new ArrayList<>();

        final long maxExactStates;

        Run(DSLContext dsl, LoadedConfig config, Actor actor, OffsetDateTime now, long maxExactStates) {
            this.maxExactStates = maxExactStates;
            this.dsl = dsl;
            this.config = config;
            this.actor = actor;
            this.now = now;
        }

        void categories() {
            Map<String, CategoryRecord> existing = dsl.selectFrom(CATEGORY).fetchMap(CATEGORY.CATEGORY_ID);
            for (CategoryDef def : config.categories().values().stream()
                    .sorted(Comparator.comparing(def -> def.id().value())).toList()) {
                String what = "category " + def.id();
                CategoryRecord row = existing.remove(def.id().value());
                if (row == null) {
                    dsl.insertInto(CATEGORY)
                            .set(CATEGORY.CATEGORY_ID, def.id().value())
                            .set(CATEGORY.ACQUISITION, def.acquisition())
                            .set(CATEGORY.CREATED_AT, now)
                            .set(CATEGORY.UPDATED_AT, now)
                            .execute();
                    created.add(what);
                } else if (!Objects.equals(row.getAcquisition(), def.acquisition()) || row.getDeprecatedAt() != null) {
                    row.setAcquisition(def.acquisition());
                    row.setDeprecatedAt(null);
                    row.setUpdatedAt(now);
                    row.store();
                    updated.add(what);
                } else {
                    unchanged.add(what);
                }
            }
            for (CategoryRecord row : existing.values()) {
                if (row.getDeprecatedAt() == null) {
                    row.setDeprecatedAt(now);
                    row.setUpdatedAt(now);
                    row.store();
                    deprecated.add("category " + row.getCategoryId());
                }
            }
        }

        void items() {
            Map<String, ItemRecord> existing = dsl.selectFrom(ITEM).fetchMap(ITEM.ITEM_ID);
            for (ItemDef def : config.items().values().stream()
                    .sorted(Comparator.comparing(def -> def.id().value())).toList()) {
                String what = "item " + def.id();
                ItemRecord row = existing.remove(def.id().value());
                String[] tags = Db.sorted(def.tags());
                if (row == null) {
                    dsl.insertInto(ITEM)
                            .set(ITEM.ITEM_ID, def.id().value())
                            .set(ITEM.CATEGORY_ID, def.category().value())
                            .set(ITEM.RARITY, (short) def.rarity())
                            .set(ITEM.TAGS, tags)
                            .set(ITEM.CREATED_AT, now)
                            .set(ITEM.UPDATED_AT, now)
                            .execute();
                    created.add(what);
                } else if (!row.getCategoryId().equals(def.category().value()) || row.getRarity() != def.rarity()) {
                    problems.add(what + " is " + row.getCategoryId() + " rarity " + row.getRarity() + "; it cannot become "
                            + def.category() + " rarity " + def.rarity() + ". Create a new item instead");
                } else if (!java.util.Arrays.equals(row.getTags(), tags) || row.getDeprecatedAt() != null) {
                    row.setTags(tags);
                    row.setDeprecatedAt(null);
                    row.setUpdatedAt(now);
                    row.store();
                    updated.add(what);
                } else {
                    unchanged.add(what);
                }
            }
            for (ItemRecord row : existing.values()) {
                if (row.getDeprecatedAt() == null) {
                    row.setDeprecatedAt(now);
                    row.setUpdatedAt(now);
                    row.store();
                    deprecated.add("item " + row.getItemId());
                }
            }
        }

        void pityPools() {
            for (PityPoolDef def : config.pityPools().values().stream()
                    .sorted(Comparator.comparing(def -> def.id().value())).toList()) {
                String what = "pity pool " + def.id();
                PityPoolRecord row = dsl.selectFrom(PITY_POOL).where(PITY_POOL.PITY_POOL_ID.eq(def.id().value())).fetchOne();
                if (row == null) {
                    dsl.insertInto(PITY_POOL)
                            .set(PITY_POOL.PITY_POOL_ID, def.id().value())
                            .set(PITY_POOL.TAGS, Db.sorted(def.tags()))
                            .set(PITY_POOL.COUNTERS, Db.sorted(def.counters()))
                            .set(PITY_POOL.CREATED_AT, now)
                            .set(PITY_POOL.UPDATED_AT, now)
                            .execute();
                    created.add(what);
                    continue;
                }
                Set<Tag> oldTags = Db.set(row.getTags(), Tag::new);
                Set<CounterKey> oldCounters = Db.set(row.getCounters(), CounterKey::new);
                Set<String> removed = new HashSet<>();
                oldTags.stream().filter(tag -> !def.tags().contains(tag)).forEach(tag -> removed.add("tag " + tag));
                oldCounters.stream().filter(c -> !def.counters().contains(c)).forEach(c -> removed.add("counter " + c));
                if (!removed.isEmpty()) {
                    problems.add(what + " can only gain tags and counters; it would lose " + removed.stream().sorted().toList()
                            + ". Players would lose that progress: use a new pity pool");
                } else if (!oldTags.equals(def.tags()) || !oldCounters.equals(def.counters())) {
                    row.setTags(Db.sorted(def.tags()));
                    row.setCounters(Db.sorted(def.counters()));
                    row.setUpdatedAt(now);
                    row.store();
                    updated.add(what);
                } else {
                    unchanged.add(what);
                }
            }
        }

        /** What pulling on each banner type costs. Replaced when changed; pulls record what they paid. */
        void pricing() {
            for (BannerTypeDef def : config.bannerTypes().values().stream()
                    .sorted(Comparator.comparing(def -> def.id().value())).toList()) {
                String what = "pricing of banner type " + def.id();
                String type = def.id().value();
                Integer[] counts = def.pullCounts().toArray(Integer[]::new);
                var row = dsl.selectFrom(BANNER_TYPE_PRICING).where(BANNER_TYPE_PRICING.BANNER_TYPE_ID.eq(type)).fetchOne();
                List<BannerTypeDef.PullCost> stored = dsl.selectFrom(BANNER_TYPE_COST)
                        .where(BANNER_TYPE_COST.BANNER_TYPE_ID.eq(type))
                        .orderBy(BANNER_TYPE_COST.POSITION)
                        .fetch(cost -> new BannerTypeDef.PullCost(new org.opengacha.common.id.CurrencyId(cost.getCurrencyId()), cost.getAmount()));
                if (row != null && java.util.Arrays.equals(row.getPullCounts(), counts) && stored.equals(def.cost())) {
                    unchanged.add(what);
                    continue;
                }
                if (row == null) {
                    dsl.insertInto(BANNER_TYPE_PRICING)
                            .set(BANNER_TYPE_PRICING.BANNER_TYPE_ID, type)
                            .set(BANNER_TYPE_PRICING.PULL_COUNTS, counts)
                            .set(BANNER_TYPE_PRICING.UPDATED_AT, now)
                            .execute();
                    created.add(what);
                } else {
                    dsl.update(BANNER_TYPE_PRICING)
                            .set(BANNER_TYPE_PRICING.PULL_COUNTS, counts)
                            .set(BANNER_TYPE_PRICING.UPDATED_AT, now)
                            .where(BANNER_TYPE_PRICING.BANNER_TYPE_ID.eq(type))
                            .execute();
                    dsl.deleteFrom(BANNER_TYPE_COST).where(BANNER_TYPE_COST.BANNER_TYPE_ID.eq(type)).execute();
                    updated.add(what);
                }
                int position = 0;
                for (BannerTypeDef.PullCost cost : def.cost()) {
                    dsl.insertInto(BANNER_TYPE_COST)
                            .set(BANNER_TYPE_COST.BANNER_TYPE_ID, type)
                            .set(BANNER_TYPE_COST.POSITION, ++position)
                            .set(BANNER_TYPE_COST.CURRENCY_ID, cost.currency().value())
                            .set(BANNER_TYPE_COST.AMOUNT, cost.amount())
                            .execute();
                }
            }
        }

        /**
         * Acquisition rules are append-only versions: a new version is stored, the same version
         * with the same content is unchanged, the same version with other content is refused.
         */
        void acquisitionRules() {
            for (AcquisitionRulesDef rules : config.acquisitionRules().values().stream()
                    .sorted(Comparator.comparing(AcquisitionRulesDef::id)).toList()) {
                String what = "acquisition rules " + rules.id() + " v" + rules.version();
                String hash = rules.contentHash();
                Integer latest = dsl.select(DSL.max(ACQUISITION_RULES_VERSION.VERSION))
                        .from(ACQUISITION_RULES_VERSION)
                        .where(ACQUISITION_RULES_VERSION.RULES_ID.eq(rules.id()))
                        .fetchOne(0, Integer.class);
                String stored = dsl.select(ACQUISITION_RULES_VERSION.CONTENT_HASH)
                        .from(ACQUISITION_RULES_VERSION)
                        .where(ACQUISITION_RULES_VERSION.RULES_ID.eq(rules.id()),
                                ACQUISITION_RULES_VERSION.VERSION.eq(rules.version()))
                        .fetchOne(ACQUISITION_RULES_VERSION.CONTENT_HASH);
                if (latest != null && latest > rules.version()) {
                    problems.add(what + " is older than v" + latest + ", which is already in force");
                    continue;
                }
                if (stored != null) {
                    if (stored.equals(hash)) {
                        unchanged.add(what);
                    } else {
                        problems.add(what + " already exists with other content; give the change a new version");
                    }
                    continue;
                }
                dsl.insertInto(ACQUISITION_RULES_VERSION)
                        .set(ACQUISITION_RULES_VERSION.RULES_ID, rules.id())
                        .set(ACQUISITION_RULES_VERSION.VERSION, rules.version())
                        .set(ACQUISITION_RULES_VERSION.CONTENT_HASH, hash)
                        .set(ACQUISITION_RULES_VERSION.CREATED_AT, now)
                        .set(ACQUISITION_RULES_VERSION.CREATED_BY, actor.id())
                        .execute();
                Map<String, AcquisitionRulesDef.Rule> subjects = new java.util.LinkedHashMap<>();
                rules.byRarity().forEach((rarity, rule) -> subjects.put("rarity:" + rarity, rule));
                rules.overrides().forEach((item, rule) -> subjects.put("item:" + item, rule));
                subjects.forEach((subject, rule) -> {
                    dsl.insertInto(ACQUISITION_RULE)
                            .set(ACQUISITION_RULE.RULES_ID, rules.id())
                            .set(ACQUISITION_RULE.VERSION, rules.version())
                            .set(ACQUISITION_RULE.SUBJECT, subject)
                            .set(ACQUISITION_RULE.MAX_COPIES, rule.maxCopies())
                            .execute();
                    ruleGrants(rules, subject, "DUPLICATE", rule.onDuplicate());
                    ruleGrants(rules, subject, "MAXED_CONVERTED", rule.onMaxed());
                });
                created.add(what);
            }
        }

        /** Campaigns have no versions: a draft can change, a published one never does. */
        void campaign(CampaignDef campaign) {
            String what = campaign.kind().label() + " " + campaign.id();
            String hash = campaign.contentHash();
            CampaignRecord row = dsl.selectFrom(CAMPAIGN)
                    .where(CAMPAIGN.KIND.eq(campaign.kind().name()), CAMPAIGN.CAMPAIGN_ID.eq(campaign.id()))
                    .fetchOne();
            if (row != null && row.getContentHash().equals(hash)) {
                unchanged.add(what);
                return;
            }
            if (row != null && row.getApprovedBy() != null && row.getPublishedBy() != null) {
                problems.add(what + " was published and is frozen, but the configuration changed it; give the change a new ID");
                return;
            }
            (row == null ? created : updated).add(what);
            if (row == null) {
                row = dsl.newRecord(CAMPAIGN);
                row.setKind(campaign.kind().name());
                row.setCampaignId(campaign.id());
            }
            row.setState(VersionState.DRAFT.name());
            row.setApprovedBy(null);
            row.setApprovedAt(null);
            row.setContent(campaign.canonical());
            row.setContentHash(hash);
            row.setSharedCode(campaign.promo() == null ? null : campaign.promo().code());
            row.setEndsAt(Db.at(campaign.until()));
            row.setAuthoredBy(actor.id());
            row.setAuthoredAt(now);
            row.store();
        }

        /** Price catalogs, policies and drop types are drafts with the same rules as shops. */
        void document(@Nullable VersionedDocument document) {
            if (document == null) {
                return;
            }
            String what = document.kind().label() + " v" + document.version();
            String hash = document.contentHash();
            Integer published = dsl.select(DSL.max(CATALOG_DOCUMENT.VERSION)).from(CATALOG_DOCUMENT)
                    .where(CATALOG_DOCUMENT.KIND.eq(document.kind().name()), CATALOG_DOCUMENT.STATE.eq(VersionState.PUBLISHED.name()))
                    .fetchOne(0, Integer.class);
            CatalogDocumentRecord row = dsl.selectFrom(CATALOG_DOCUMENT)
                    .where(CATALOG_DOCUMENT.KIND.eq(document.kind().name()), CATALOG_DOCUMENT.VERSION.eq(document.version()))
                    .fetchOne();
            if (row != null && row.getContentHash().equals(hash)) {
                unchanged.add(what);
                return;
            }
            if (published != null && published > document.version()) {
                problems.add(what + " is older than v" + published + ", which is already in force");
                return;
            }
            if (row != null && row.getState().equals(VersionState.PUBLISHED.name())) {
                problems.add(what + " is published and frozen, but the configuration changed it; give the change a new version");
                return;
            }
            (row == null ? created : updated).add(what);
            if (row == null) {
                row = dsl.newRecord(CATALOG_DOCUMENT);
                row.setKind(document.kind().name());
                row.setVersion(document.version());
            }
            row.setState(VersionState.DRAFT.name());
            row.setApprovedBy(null);
            row.setApprovedAt(null);
            row.setContent(document.canonical());
            row.setContentHash(hash);
            row.setAuthoredBy(actor.id());
            row.setAuthoredAt(now);
            row.store();
        }

        /** Store products are append-only versions, like acquisition rules. */
        void storeProducts() {
            StoreProductsDef products = config.storeProducts();
            if (products == null) {
                return;
            }
            String what = "store products v" + products.version();
            String hash = products.contentHash();
            Integer latest = dsl.select(DSL.max(STORE_PRODUCTS_VERSION.VERSION)).from(STORE_PRODUCTS_VERSION).fetchOne(0, Integer.class);
            if (latest != null && latest > products.version()) {
                problems.add(what + " is older than v" + latest + ", which is already in force");
                return;
            }
            if (latest != null && latest == products.version()) {
                String stored = dsl.select(STORE_PRODUCTS_VERSION.CONTENT_HASH).from(STORE_PRODUCTS_VERSION)
                        .where(STORE_PRODUCTS_VERSION.VERSION.eq(latest)).fetchOne(STORE_PRODUCTS_VERSION.CONTENT_HASH);
                if (hash.equals(stored)) {
                    unchanged.add(what);
                } else {
                    problems.add(what + " already exists with other content; give the change a new version");
                }
                return;
            }
            dsl.insertInto(STORE_PRODUCTS_VERSION)
                    .set(STORE_PRODUCTS_VERSION.VERSION, products.version())
                    .set(STORE_PRODUCTS_VERSION.CONTENT_HASH, hash)
                    .set(STORE_PRODUCTS_VERSION.CREATED_AT, now)
                    .set(STORE_PRODUCTS_VERSION.CREATED_BY, actor.id())
                    .execute();
            for (StoreProductsDef.Product product : products.products()) {
                dsl.insertInto(STORE_PRODUCT)
                        .set(STORE_PRODUCT.VERSION, products.version())
                        .set(STORE_PRODUCT.PRODUCT_ID, product.id())
                        .execute();
                product.storeIds().forEach((store, storeId) -> dsl.insertInto(STORE_PRODUCT_LISTING)
                        .set(STORE_PRODUCT_LISTING.VERSION, products.version())
                        .set(STORE_PRODUCT_LISTING.PLATFORM, store.name())
                        .set(STORE_PRODUCT_LISTING.STORE_PRODUCT_ID, storeId)
                        .set(STORE_PRODUCT_LISTING.PRODUCT_ID, product.id())
                        .execute());
                for (StoreProductsDef.Grant grant : product.grants()) {
                    dsl.insertInto(STORE_PRODUCT_GRANT)
                            .set(STORE_PRODUCT_GRANT.VERSION, products.version())
                            .set(STORE_PRODUCT_GRANT.PRODUCT_ID, product.id())
                            .set(STORE_PRODUCT_GRANT.CURRENCY_ID, grant.currency().value())
                            .set(STORE_PRODUCT_GRANT.KIND, grant.paid() ? "PAID" : "FREE")
                            .set(STORE_PRODUCT_GRANT.AMOUNT, grant.amount())
                            .execute();
                }
            }
            created.add(what);
        }

        private void ruleGrants(AcquisitionRulesDef rules, String subject, String outcome,
                List<AcquisitionRulesDef.CurrencyGrant> grants) {
            for (AcquisitionRulesDef.CurrencyGrant grant : grants) {
                dsl.insertInto(ACQUISITION_RULE_GRANT)
                        .set(ACQUISITION_RULE_GRANT.RULES_ID, rules.id())
                        .set(ACQUISITION_RULE_GRANT.VERSION, rules.version())
                        .set(ACQUISITION_RULE_GRANT.SUBJECT, subject)
                        .set(ACQUISITION_RULE_GRANT.OUTCOME, outcome)
                        .set(ACQUISITION_RULE_GRANT.CURRENCY_ID, grant.currency().value())
                        .set(ACQUISITION_RULE_GRANT.AMOUNT, grant.amount())
                        .execute();
            }
        }

        /**
         * Grant sources keep their current policy in grant_source_rule; every change is logged in
         * grant_source_change with the importing actor. Sources no longer configured are
         * deprecated and refuse grants.
         */
        void grantSources() {
            Map<String, GrantSourceRecord> existing = dsl.selectFrom(GRANT_SOURCE).fetchMap(GRANT_SOURCE.SOURCE_ID);
            for (GrantSourceDef source : config.grantSources().values().stream()
                    .sorted(Comparator.comparing(GrantSourceDef::id)).toList()) {
                String what = "grant source " + source.id();
                String policy = source.canonical();
                GrantSourceRecord row = existing.remove(source.id());
                if (row != null && row.getPolicy().equals(policy) && row.getDeprecatedAt() == null) {
                    unchanged.add(what);
                    continue;
                }
                String[] requires = source.requires().stream().sorted().toArray(String[]::new);
                if (row == null) {
                    dsl.insertInto(GRANT_SOURCE)
                            .set(GRANT_SOURCE.SOURCE_ID, source.id())
                            .set(GRANT_SOURCE.REQUIRES, requires)
                            .set(GRANT_SOURCE.POLICY, policy)
                            .set(GRANT_SOURCE.CREATED_AT, now)
                            .set(GRANT_SOURCE.UPDATED_AT, now)
                            .execute();
                    created.add(what);
                } else {
                    dsl.update(GRANT_SOURCE)
                            .set(GRANT_SOURCE.REQUIRES, requires)
                            .set(GRANT_SOURCE.POLICY, policy)
                            .set(GRANT_SOURCE.UPDATED_AT, now)
                            .setNull(GRANT_SOURCE.DEPRECATED_AT)
                            .where(GRANT_SOURCE.SOURCE_ID.eq(source.id()))
                            .execute();
                    dsl.deleteFrom(GRANT_SOURCE_RULE).where(GRANT_SOURCE_RULE.SOURCE_ID.eq(source.id())).execute();
                    updated.add(what);
                }
                for (String subject : source.allowed()) {
                    dsl.insertInto(GRANT_SOURCE_RULE)
                            .set(GRANT_SOURCE_RULE.SOURCE_ID, source.id())
                            .set(GRANT_SOURCE_RULE.SUBJECT, subject)
                            .set(GRANT_SOURCE_RULE.MAX_PER_GRANT, source.maxPerGrant().get(subject))
                            .set(GRANT_SOURCE_RULE.MAX_PER_DAY, source.maxPerPlayerPerDay().get(subject))
                            .set(GRANT_SOURCE_RULE.APPROVAL_ABOVE, source.approvalAbove().get(subject))
                            .execute();
                }
                logSourceChange(source.id(), policy);
            }
            for (GrantSourceRecord row : existing.values()) {
                if (row.getDeprecatedAt() == null) {
                    dsl.update(GRANT_SOURCE)
                            .set(GRANT_SOURCE.DEPRECATED_AT, now)
                            .set(GRANT_SOURCE.UPDATED_AT, now)
                            .where(GRANT_SOURCE.SOURCE_ID.eq(row.getSourceId()))
                            .execute();
                    logSourceChange(row.getSourceId(), "deprecated");
                    deprecated.add("grant source " + row.getSourceId());
                }
            }
        }

        private void logSourceChange(String source, String policy) {
            dsl.insertInto(GRANT_SOURCE_CHANGE)
                    .set(GRANT_SOURCE_CHANGE.SOURCE_ID, source)
                    .set(GRANT_SOURCE_CHANGE.POLICY, policy)
                    .set(GRANT_SOURCE_CHANGE.CHANGED_AT, now)
                    .set(GRANT_SOURCE_CHANGE.CHANGED_BY, actor.id())
                    .execute();
        }

        void currencies() {
            Map<String, CurrencyRecord> existing = dsl.selectFrom(CURRENCY).fetchMap(CURRENCY.CURRENCY_ID);
            for (CurrencyDef def : config.currencies().values().stream()
                    .sorted(Comparator.comparing(def -> def.id().value())).toList()) {
                String what = "currency " + def.id();
                CurrencyRecord row = existing.remove(def.id().value());
                if (row == null) {
                    CurrencyRecord fresh = dsl.newRecord(CURRENCY);
                    fresh.setCurrencyId(def.id().value());
                    fresh.setKind(def.kind().name());
                    fresh.setScopeType(def.scope().type().name());
                    fresh.setScopeRef(def.scope().ref());
                    fillCurrency(fresh, def);
                    fresh.setCreatedAt(now);
                    fresh.setUpdatedAt(now);
                    fresh.insert();
                    created.add(what);
                } else if (!row.getKind().equals(def.kind().name()) || !row.getScopeType().equals(def.scope().type().name())
                        || !Objects.equals(row.getScopeRef(), def.scope().ref())) {
                    problems.add(what + " is " + row.getKind() + " scoped " + row.getScopeType()
                            + (row.getScopeRef() == null ? "" : " " + row.getScopeRef())
                            + "; its kind and scope cannot change. Create a new currency instead");
                } else {
                    CurrencyRecord wanted = dsl.newRecord(CURRENCY);
                    fillCurrency(wanted, def);
                    if (!sameSettings(row, wanted) || row.getDeprecatedAt() != null) {
                        fillCurrency(row, def);
                        row.setDeprecatedAt(null);
                        row.setUpdatedAt(now);
                        row.store();
                        updated.add(what);
                    } else {
                        unchanged.add(what);
                    }
                }
            }
            for (CurrencyRecord row : existing.values()) {
                if (row.getDeprecatedAt() == null) {
                    row.setDeprecatedAt(now);
                    row.setUpdatedAt(now);
                    row.store();
                    deprecated.add("currency " + row.getCurrencyId());
                }
            }
        }

        /** jOOQ marks a field changed on any set, so compare the settings themselves. */
        private static boolean sameSettings(CurrencyRecord a, CurrencyRecord b) {
            return Objects.equals(a.getCap(), b.getCap())
                    && Objects.equals(a.getOverflowAction(), b.getOverflowAction())
                    && Objects.equals(a.getOverflowTo(), b.getOverflowTo())
                    && Objects.equals(a.getOverflowFrom(), b.getOverflowFrom())
                    && Objects.equals(a.getOverflowToUnits(), b.getOverflowToUnits())
                    && Objects.equals(a.getScopeEndAction(), b.getScopeEndAction())
                    && Objects.equals(a.getScopeEndTo(), b.getScopeEndTo())
                    && Objects.equals(a.getScopeEndFrom(), b.getScopeEndFrom())
                    && Objects.equals(a.getScopeEndToUnits(), b.getScopeEndToUnits())
                    && java.util.Arrays.equals(a.getSpendOrder(), b.getSpendOrder());
        }

        private static void fillCurrency(CurrencyRecord row, CurrencyDef def) {
            row.setCap(def.cap());
            CurrencyDef.Policy overflow = def.onOverflow();
            row.setOverflowAction(overflow == null ? null : overflow.action().name());
            row.setOverflowTo(overflow == null || overflow.to() == null ? null : overflow.to().value());
            row.setOverflowFrom(overflow == null || overflow.to() == null ? null : overflow.fromUnits());
            row.setOverflowToUnits(overflow == null || overflow.to() == null ? null : overflow.toUnits());
            CurrencyDef.Policy scopeEnd = def.onScopeEnd();
            row.setScopeEndAction(scopeEnd == null ? null : scopeEnd.action().name());
            row.setScopeEndTo(scopeEnd == null || scopeEnd.to() == null ? null : scopeEnd.to().value());
            row.setScopeEndFrom(scopeEnd == null || scopeEnd.to() == null ? null : scopeEnd.fromUnits());
            row.setScopeEndToUnits(scopeEnd == null || scopeEnd.to() == null ? null : scopeEnd.toUnits());
            row.setSpendOrder(def.spendOrder().stream().map(Enum::name).toArray(String[]::new));
        }

        void bannerTypes() {
            for (BannerTypeDef def : config.bannerTypes().values().stream()
                    .sorted(Comparator.comparing(def -> def.id().value())).toList()) {
                String what = "banner type " + def.id();
                BannerTypeRecord row = dsl.selectFrom(BANNER_TYPE)
                        .where(BANNER_TYPE.BANNER_TYPE_ID.eq(def.id().value())).fetchOne();
                if (row == null) {
                    dsl.insertInto(BANNER_TYPE)
                            .set(BANNER_TYPE.BANNER_TYPE_ID, def.id().value())
                            .set(BANNER_TYPE.PITY_POOL_ID, def.pityPool().value())
                            .set(BANNER_TYPE.TAGS, Db.sorted(def.tags()))
                            .set(BANNER_TYPE.CREATED_AT, now)
                            .execute();
                    created.add(what);
                } else if (!row.getPityPoolId().equals(def.pityPool().value())
                        || !Db.set(row.getTags(), Tag::new).equals(def.tags())) {
                    problems.add(what + " cannot change (pity pool " + row.getPityPoolId() + ", tags "
                            + List.of(row.getTags()) + "): moving it would move players' pity. Use a new banner type");
                } else {
                    unchanged.add(what);
                }
            }
        }

        void rateTables() {
            List<ConfiguredTable> tables = config.rateTables().values().stream()
                    .sorted(Comparator.comparing((ConfiguredTable t) -> t.ref().id()).thenComparingInt(t -> t.ref().version()))
                    .toList();
            for (ConfiguredTable table : tables) {
                VersionRef ref = table.ref();
                String what = "rate table " + ref;
                if (table.longRunRates() == LongRunRates.EXACT) {
                    StateBound bound = StateBound.of(table.table());
                    if (bound.states() > maxExactStates) {
                        problems.add(new StateLimitException(bound, maxExactStates).getMessage());
                        continue;
                    }
                }
                RateTableVersionRecord row = dsl.selectFrom(RATE_TABLE_VERSION)
                        .where(RATE_TABLE_VERSION.RATE_TABLE_ID.eq(ref.id()), RATE_TABLE_VERSION.VERSION.eq(ref.version()))
                        .fetchOne();
                if (row != null && row.getContentHash().equals(table.hash())) {
                    unchanged.add(what);
                    continue;
                }
                String snapshot = ConfigWriter.snapshot(table, config);
                if (row == null) {
                    dsl.insertInto(RATE_TABLE_VERSION)
                            .set(RATE_TABLE_VERSION.RATE_TABLE_ID, ref.id())
                            .set(RATE_TABLE_VERSION.VERSION, ref.version())
                            .set(RATE_TABLE_VERSION.PITY_POOL_ID, table.table().pityPool().value())
                            .set(RATE_TABLE_VERSION.STATE, VersionState.DRAFT.name())
                            .set(RATE_TABLE_VERSION.CONTENT_HASH, table.hash())
                            .set(RATE_TABLE_VERSION.SNAPSHOT, snapshot)
                            .set(RATE_TABLE_VERSION.AUTHORED_BY, actor.id())
                            .set(RATE_TABLE_VERSION.AUTHORED_AT, now)
                            .execute();
                    created.add(what);
                } else if (row.getState().equals(VersionState.PUBLISHED.name())) {
                    problems.add(what + " is published and frozen, but the configuration changed it. Publish it as a new version");
                } else {
                    row.setPityPoolId(table.table().pityPool().value());
                    row.setState(VersionState.DRAFT.name());
                    row.setContentHash(table.hash());
                    row.setSnapshot(snapshot);
                    row.setAuthoredBy(actor.id());
                    row.setAuthoredAt(now);
                    row.setApprovedBy(null);
                    row.setApprovedAt(null);
                    row.store();
                    updated.add(what);
                }
            }
        }

        void banners() {
            Set<String> regionCodes = new HashSet<>(dsl.select(REGION.CODE).from(REGION).fetch(REGION.CODE));
            for (BannerDef def : config.banners().values().stream()
                    .sorted(Comparator.comparing(def -> def.id().value())).toList()) {
                String what = "banner " + def.id();
                for (String region : def.overlays().keySet()) {
                    if (!regionCodes.contains(region)) {
                        problems.add(what + ": overlay for unknown region '" + region + "'");
                    }
                }
                BannerRecord row = dsl.selectFrom(BANNER).where(BANNER.BANNER_ID.eq(def.id().value())).fetchOne();
                if (row != null && BannerRows.definition(dsl, row).equals(def.withoutLocation())) {
                    unchanged.add(what);
                    continue;
                }
                if (row == null) {
                    BannerRecord fresh = dsl.newRecord(BANNER);
                    BannerRows.fill(fresh, def);
                    fresh.setState(VersionState.DRAFT.name());
                    fresh.setAuthoredBy(actor.id());
                    fresh.setAuthoredAt(now);
                    fresh.insert();
                    BannerRows.insertOverlays(dsl, def);
                    created.add(what);
                } else if (row.getState().equals(VersionState.PUBLISHED.name())) {
                    problems.add(what + " is published and frozen, but the configuration changed it."
                            + " Change its schedule, pause it or rebind its rates instead");
                } else {
                    // back to draft first: the overlay trigger only allows changes in a draft
                    row.setState(VersionState.DRAFT.name());
                    row.setApprovedBy(null);
                    row.setApprovedAt(null);
                    row.store();
                    BannerRows.fill(row, def);
                    row.setAuthoredBy(actor.id());
                    row.setAuthoredAt(now);
                    row.store();
                    dsl.deleteFrom(BANNER_OVERLAY).where(BANNER_OVERLAY.BANNER_ID.eq(def.id().value())).execute();
                    BannerRows.insertOverlays(dsl, def);
                    updated.add(what);
                }
            }
        }
    
        /**
         * Shop versions are drafts like rate tables: an unchanged one is unchanged, a changed draft or
         * approved one is replaced and a draft again, a changed published one is refused, and a
         * version older than one in force is refused.
         */
        void shops() {
            for (ShopDef shop : config.shops().values().stream().sorted(Comparator.comparing(ShopDef::id)).toList()) {
                String what = "shop " + shop.id() + " v" + shop.version();
                String hash = shop.contentHash();
                Integer published = dsl.select(DSL.max(SHOP_VERSION.VERSION)).from(SHOP_VERSION)
                        .where(SHOP_VERSION.SHOP_ID.eq(shop.id()).and(SHOP_VERSION.STATE.eq(VersionState.PUBLISHED.name())))
                        .fetchOne(0, Integer.class);
                ShopVersionRecord row = dsl.selectFrom(SHOP_VERSION)
                        .where(SHOP_VERSION.SHOP_ID.eq(shop.id()), SHOP_VERSION.VERSION.eq(shop.version()))
                        .fetchOne();
                if (row != null && row.getContentHash().equals(hash)) {
                    unchanged.add(what);
                } else if (published != null && published > shop.version()) {
                    problems.add(what + " is older than v" + published + ", which is already in force");
                } else if (row == null) {
                    dsl.insertInto(SHOP_VERSION)
                            .set(SHOP_VERSION.SHOP_ID, shop.id())
                            .set(SHOP_VERSION.VERSION, shop.version())
                            .set(SHOP_VERSION.STATE, VersionState.DRAFT.name())
                            .set(SHOP_VERSION.CONTENT_HASH, hash)
                            .set(SHOP_VERSION.AUTHORED_BY, actor.id())
                            .set(SHOP_VERSION.AUTHORED_AT, now)
                            .execute();
                    ShopRows.insertOffers(dsl, shop);
                    created.add(what);
                } else if (row.getState().equals(VersionState.PUBLISHED.name())) {
                    problems.add(what + " is published and frozen, but the configuration changed it; give the change a new version");
                } else {
                    // back to draft first: the trigger only lets a draft's offers change
                    row.setState(VersionState.DRAFT.name());
                    row.setApprovedBy(null);
                    row.setApprovedAt(null);
                    row.store();
                    dsl.deleteFrom(SHOP_OFFER)
                            .where(SHOP_OFFER.SHOP_ID.eq(shop.id()), SHOP_OFFER.VERSION.eq(shop.version()))
                            .execute();
                    row.setContentHash(hash);
                    row.setAuthoredBy(actor.id());
                    row.setAuthoredAt(now);
                    row.store();
                    ShopRows.insertOffers(dsl, shop);
                    updated.add(what);
                }
            }
        }
    }
}
