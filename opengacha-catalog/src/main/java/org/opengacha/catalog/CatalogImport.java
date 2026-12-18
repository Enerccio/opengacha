package org.opengacha.catalog;

import org.opengacha.common.id.Actor;
import static org.opengacha.persistence.jooq.Tables.BANNER;
import static org.opengacha.persistence.jooq.Tables.BANNER_OVERLAY;
import static org.opengacha.persistence.jooq.Tables.BANNER_TYPE;
import static org.opengacha.persistence.jooq.Tables.CATEGORY;
import static org.opengacha.persistence.jooq.Tables.CURRENCY;
import static org.opengacha.persistence.jooq.Tables.ITEM;
import static org.opengacha.persistence.jooq.Tables.PITY_POOL;
import static org.opengacha.persistence.jooq.Tables.RATE_TABLE_VERSION;
import static org.opengacha.persistence.jooq.Tables.REGION;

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
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.Tag;
import org.opengacha.config.BannerDef;
import org.opengacha.config.BannerTypeDef;
import org.opengacha.config.BundleChecks;
import org.opengacha.config.CategoryDef;
import org.opengacha.config.CurrencyDef;
import org.opengacha.config.ConfigWriter;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.ItemDef;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.PityPoolDef;
import org.opengacha.config.VersionRef;
import org.opengacha.persistence.jooq.tables.records.BannerRecord;
import org.opengacha.persistence.jooq.tables.records.BannerTypeRecord;
import org.opengacha.persistence.jooq.tables.records.CategoryRecord;
import org.opengacha.persistence.jooq.tables.records.CurrencyRecord;
import org.opengacha.persistence.jooq.tables.records.ItemRecord;
import org.opengacha.persistence.jooq.tables.records.PityPoolRecord;
import org.opengacha.persistence.jooq.tables.records.RateTableVersionRecord;

/**
 * Stores a configuration bundle (design §14.5): the complete set of configuration files, loaded
 * and validated by {@code ConfigLoader}.
 *
 * <ul>
 *   <li>Categories and items are created or updated. Ones the bundle no longer has are deprecated,
 *       never deleted; an item's category and rarity can never change.
 *   <li>Pity pools can gain tags and counters, never lose them. Banner types never change.
 *   <li>Rate tables and banners become drafts. Re-importing an unchanged one changes nothing;
 *       a changed draft or approved one is replaced and is a draft again; a changed published one is
 *       refused: publish a new version instead.
 * </ul>
 *
 * Everything that is refused is reported together, and nothing is stored.
 */
public final class CatalogImport {

    private final Clock clock;

    public CatalogImport(Clock clock) {
        this.clock = clock;
    }

    /** @throws org.opengacha.common.error.DomainException a conflict listing everything refused */
    public ImportReport importConfig(DSLContext dsl, LoadedConfig config, Actor actor) {
        Run run = new Run(dsl, config, actor, Db.now(clock));
        BundleChecks.check(config).forEach(problem -> run.problems.add(problem.toString()));
        run.categories();
        run.items();
        run.pityPools();
        run.bannerTypes();
        run.currencies();
        run.rateTables();
        run.banners();
        if (!run.problems.isEmpty()) {
            throw Db.conflict("The configuration cannot be imported", run.problems);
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

        Run(DSLContext dsl, LoadedConfig config, Actor actor, OffsetDateTime now) {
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
    }
}
