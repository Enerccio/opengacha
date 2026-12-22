package org.opengacha.catalog;

import static org.opengacha.persistence.jooq.Tables.CATALOG_DOCUMENT;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.Actor;
import org.opengacha.config.DropTypesDef;
import org.opengacha.config.JurisdictionPoliciesDef;
import org.opengacha.config.PriceCatalogDef;
import org.opengacha.config.VersionedDocument;
import org.opengacha.config.VersionedDocument.Kind;
import org.opengacha.persistence.jooq.tables.records.CatalogDocumentRecord;

/**
 * The lifecycle of price catalogs, jurisdiction policies and drop types, as of shops and rate tables (design
 * §9.1): DRAFT → APPROVED (by a second person) → PUBLISHED and frozen. The highest published
 * version of a kind is in force.
 */
public final class CatalogDocuments {

    private final Clock clock;

    public CatalogDocuments(Clock clock) {
        this.clock = clock;
    }

    public VersionState state(DSLContext dsl, Kind kind, int version) {
        return VersionState.valueOf(row(dsl, kind, version).getState());
    }

    /** Approves a draft. The approver must not be its author. */
    public void approve(DSLContext dsl, Kind kind, int version, Actor approver) {
        CatalogDocumentRecord row = row(dsl, kind, version);
        requireState(row, VersionState.DRAFT, "approved");
        if (row.getAuthoredBy().equals(approver.id())) {
            throw Db.forbidden(name(row) + " was authored by " + approver + ", who cannot also approve it");
        }
        read(row);
        row.setState(VersionState.APPROVED.name());
        row.setApprovedBy(approver.id());
        row.setApprovedAt(Db.now(clock));
        row.store();
        Db.changed(dsl, clock, kind.name().toLowerCase(java.util.Locale.ROOT), "v" + version, row.getState(), approver);
    }

    /** Sends an approved version back to draft. */
    public void reject(DSLContext dsl, Kind kind, int version, Actor actor) {
        CatalogDocumentRecord row = row(dsl, kind, version);
        requireState(row, VersionState.APPROVED, "rejected");
        row.setState(VersionState.DRAFT.name());
        row.setApprovedBy(null);
        row.setApprovedAt(null);
        row.store();
        Db.changed(dsl, clock, kind.name().toLowerCase(java.util.Locale.ROOT), "v" + version, row.getState(), actor);
    }

    /** Publishes an approved version, freezing it; it must be newer than the one in force. */
    public void publish(DSLContext dsl, Kind kind, int version, Actor publisher) {
        CatalogDocumentRecord row = row(dsl, kind, version);
        requireState(row, VersionState.APPROVED, "published");
        read(row);
        CatalogDocumentRecord current = latest(dsl, kind, null);
        if (current != null && current.getVersion() > version) {
            throw Db.conflict(name(row) + " is older than v" + current.getVersion() + ", which is already in force");
        }
        row.setState(VersionState.PUBLISHED.name());
        row.setPublishedBy(publisher.id());
        row.setPublishedAt(Db.now(clock));
        row.store();
        Db.changed(dsl, clock, kind.name().toLowerCase(java.util.Locale.ROOT), "v" + version, row.getState(), publisher);
    }

    /** Any version, published or not, verified against its content hash. */
    public VersionedDocument version(DSLContext dsl, Kind kind, int version) {
        return read(row(dsl, kind, version));
    }

    /** The price catalog in force. */
    public Optional<PriceCatalogDef> prices(DSLContext dsl) {
        return Optional.ofNullable(latest(dsl, Kind.PRICE_CATALOG, null)).map(row -> (PriceCatalogDef) read(row));
    }

    /** The price catalog that was in force at a time; the first one ever, for times before it. */
    public Optional<PriceCatalogDef> prices(DSLContext dsl, Instant at) {
        CatalogDocumentRecord row = latest(dsl, Kind.PRICE_CATALOG, at);
        if (row == null) {
            row = dsl.selectFrom(CATALOG_DOCUMENT).where(published(Kind.PRICE_CATALOG))
                    .orderBy(CATALOG_DOCUMENT.VERSION).limit(1).fetchOne();
        }
        return Optional.ofNullable(row).map(found -> (PriceCatalogDef) read(found));
    }

    /** The jurisdiction policies in force. */
    public Optional<JurisdictionPoliciesDef> policies(DSLContext dsl) {
        return Optional.ofNullable(latest(dsl, Kind.JURISDICTION_POLICIES, null)).map(row -> (JurisdictionPoliciesDef) read(row));
    }

    /** The drop types in force. */
    public Optional<DropTypesDef> dropTypes(DSLContext dsl) {
        return Optional.ofNullable(latest(dsl, Kind.DROP_TYPES, null)).map(row -> (DropTypesDef) read(row));
    }

    private static @Nullable CatalogDocumentRecord latest(DSLContext dsl, Kind kind, @Nullable Instant at) {
        Condition condition = published(kind);
        if (at != null) {
            condition = condition.and(CATALOG_DOCUMENT.PUBLISHED_AT.le(Db.at(at)));
        }
        return dsl.selectFrom(CATALOG_DOCUMENT).where(condition).orderBy(CATALOG_DOCUMENT.VERSION.desc()).limit(1).fetchOne();
    }

    private static Condition published(Kind kind) {
        return CATALOG_DOCUMENT.KIND.eq(kind.name()).and(CATALOG_DOCUMENT.STATE.eq(VersionState.PUBLISHED.name()));
    }

    private static VersionedDocument read(CatalogDocumentRecord row) {
        VersionedDocument document = switch (Kind.valueOf(row.getKind())) {
            case PRICE_CATALOG -> PriceCatalogDef.parse(row.getVersion(), row.getContent());
            case JURISDICTION_POLICIES -> JurisdictionPoliciesDef.parse(row.getVersion(), row.getContent());
            case DROP_TYPES -> DropTypesDef.parse(row.getVersion(), row.getContent());
        };
        if (!document.contentHash().equals(row.getContentHash())) {
            throw new IllegalStateException("Content hash mismatch for " + name(row) + ": stored " + row.getContentHash()
                    + ", its content gives " + document.contentHash() + ". It is not what was imported");
        }
        return document;
    }

    private static CatalogDocumentRecord row(DSLContext dsl, Kind kind, int version) {
        CatalogDocumentRecord row = dsl.selectFrom(CATALOG_DOCUMENT)
                .where(CATALOG_DOCUMENT.KIND.eq(kind.name()), CATALOG_DOCUMENT.VERSION.eq(version))
                .fetchOne();
        if (row == null) {
            throw Db.notFound(kind.label(), "v" + version);
        }
        return row;
    }

    private static String name(CatalogDocumentRecord row) {
        return Kind.valueOf(row.getKind()).label() + " v" + row.getVersion();
    }

    private static void requireState(CatalogDocumentRecord row, VersionState state, String action) {
        if (!row.getState().equals(state.name())) {
            throw Db.conflict(name(row) + " is " + row.getState() + "; only a " + state + " version can be " + action);
        }
    }
}
