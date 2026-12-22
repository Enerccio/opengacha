package org.opengacha.admin;

import static org.opengacha.persistence.jooq.Tables.BANNER;
import static org.opengacha.persistence.jooq.Tables.CATALOG_DOCUMENT;
import static org.opengacha.persistence.jooq.Tables.CURRENCY;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE;
import static org.opengacha.persistence.jooq.Tables.ITEM;
import static org.opengacha.persistence.jooq.Tables.RATE_TABLE_VERSION;
import static org.opengacha.persistence.jooq.Tables.SHOP_VERSION;

import java.time.OffsetDateTime;
import java.util.List;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;

/**
 * What the catalog holds, for the admin console: every rate table version, banner and shop
 * version with its lifecycle state. Read-only; changes go through the catalog's own classes.
 */
public final class CatalogOverview {

    public List<VersionSummary> rateTables(DSLContext dsl) {
        return dsl.selectFrom(RATE_TABLE_VERSION)
                .orderBy(RATE_TABLE_VERSION.RATE_TABLE_ID, RATE_TABLE_VERSION.VERSION)
                .fetch(row -> new VersionSummary(row.getRateTableId(), row.getVersion(), row.getState(),
                        "pity pool " + row.getPityPoolId(), row.getAuthoredBy(), row.getAuthoredAt().toInstant(),
                        row.getApprovedBy(), instant(row.getApprovedAt()), row.getPublishedBy(), instant(row.getPublishedAt())));
    }

    public List<VersionSummary> banners(DSLContext dsl) {
        return dsl.selectFrom(BANNER)
                .orderBy(BANNER.BANNER_ID)
                .fetch(row -> new VersionSummary(row.getBannerId(), 0, row.getState(),
                        row.getBannerTypeId() + ", rates " + row.getRateTableId() + " v" + row.getRateTableVersion(),
                        row.getAuthoredBy(), row.getAuthoredAt().toInstant(), row.getApprovedBy(), instant(row.getApprovedAt()),
                        row.getPublishedBy(), instant(row.getPublishedAt())));
    }

    public List<VersionSummary> shops(DSLContext dsl) {
        return dsl.selectFrom(SHOP_VERSION)
                .orderBy(SHOP_VERSION.SHOP_ID, SHOP_VERSION.VERSION)
                .fetch(row -> new VersionSummary(row.getShopId(), row.getVersion(), row.getState(), "",
                        row.getAuthoredBy(), row.getAuthoredAt().toInstant(), row.getApprovedBy(), instant(row.getApprovedAt()),
                        row.getPublishedBy(), instant(row.getPublishedAt())));
    }

    /** Price catalog or jurisdiction policy versions, by {@code VersionedDocument.Kind} name. */
    public List<VersionSummary> documents(DSLContext dsl, String kind) {
        return dsl.selectFrom(CATALOG_DOCUMENT)
                .where(CATALOG_DOCUMENT.KIND.eq(kind))
                .orderBy(CATALOG_DOCUMENT.VERSION)
                .fetch(row -> new VersionSummary(row.getKind().toLowerCase(java.util.Locale.ROOT), row.getVersion(), row.getState(), "",
                        row.getAuthoredBy(), row.getAuthoredAt().toInstant(), row.getApprovedBy(), instant(row.getApprovedAt()),
                        row.getPublishedBy(), instant(row.getPublishedAt())));
    }

    /** Currency IDs with their kind (PREMIUM, STANDARD, TOKEN), by ID. */
    public java.util.Map<String, String> currencies(DSLContext dsl) {
        java.util.Map<String, String> kinds = new java.util.TreeMap<>();
        dsl.select(CURRENCY.CURRENCY_ID, CURRENCY.KIND).from(CURRENCY).forEach(r -> kinds.put(r.value1(), r.value2()));
        return kinds;
    }

    /** Grant sources in use, by ID. */
    public List<String> grantSources(DSLContext dsl) {
        return dsl.select(GRANT_SOURCE.SOURCE_ID).from(GRANT_SOURCE).where(GRANT_SOURCE.DEPRECATED_AT.isNull())
                .orderBy(GRANT_SOURCE.SOURCE_ID).fetch(GRANT_SOURCE.SOURCE_ID);
    }

    /** Item IDs not deprecated, by ID. */
    public List<String> items(DSLContext dsl) {
        return dsl.select(ITEM.ITEM_ID).from(ITEM).where(ITEM.DEPRECATED_AT.isNull()).orderBy(ITEM.ITEM_ID).fetch(ITEM.ITEM_ID);
    }

    private static java.time.@Nullable Instant instant(@Nullable OffsetDateTime at) {
        return at == null ? null : at.toInstant();
    }
}
