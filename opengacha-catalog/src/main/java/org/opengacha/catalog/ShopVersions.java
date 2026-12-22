package org.opengacha.catalog;

import static org.opengacha.persistence.jooq.Tables.SHOP_VERSION;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.opengacha.common.id.Actor;
import org.opengacha.config.ShopDef;
import org.opengacha.config.VersionRef;
import org.opengacha.persistence.jooq.tables.records.ShopVersionRecord;

/**
 * The lifecycle of shop versions, like rate tables (design §9.1): DRAFT → APPROVED (by a second
 * person) → PUBLISHED and frozen. The highest published version of a shop is the one in force;
 * publishing a new version replaces the old one, which stays for the purchases that used it.
 */
public final class ShopVersions {

    private final Clock clock;

    public ShopVersions(Clock clock) {
        this.clock = clock;
    }

    public VersionState state(DSLContext dsl, VersionRef ref) {
        return VersionState.valueOf(row(dsl, ref).getState());
    }

    /** Approves a draft. The approver must not be its author. */
    public void approve(DSLContext dsl, VersionRef ref, Actor approver) {
        ShopVersionRecord row = row(dsl, ref);
        requireState(row, VersionState.DRAFT, "approved");
        if (row.getAuthoredBy().equals(approver.id())) {
            throw Db.forbidden("shop " + ref + " was authored by " + approver + ", who cannot also approve it");
        }
        verified(dsl, row);
        row.setState(VersionState.APPROVED.name());
        row.setApprovedBy(approver.id());
        row.setApprovedAt(Db.now(clock));
        row.store();
        Db.changed(dsl, clock, "shop", ref, row.getState(), approver);
    }

    /** Sends an approved version back to draft. */
    public void reject(DSLContext dsl, VersionRef ref, Actor actor) {
        ShopVersionRecord row = row(dsl, ref);
        requireState(row, VersionState.APPROVED, "rejected");
        row.setState(VersionState.DRAFT.name());
        row.setApprovedBy(null);
        row.setApprovedAt(null);
        row.store();
        Db.changed(dsl, clock, "shop", ref, row.getState(), actor);
    }

    /** Publishes an approved version, freezing it; it must be newer than the one in force. */
    public void publish(DSLContext dsl, VersionRef ref, Actor publisher) {
        ShopVersionRecord row = row(dsl, ref);
        requireState(row, VersionState.APPROVED, "published");
        verified(dsl, row);
        Integer current = dsl.select(DSL.max(SHOP_VERSION.VERSION)).from(SHOP_VERSION)
                .where(SHOP_VERSION.SHOP_ID.eq(ref.id()).and(SHOP_VERSION.STATE.eq(VersionState.PUBLISHED.name())))
                .fetchOne(0, Integer.class);
        if (current != null && current > ref.version()) {
            throw Db.conflict("shop " + ref + " is older than v" + current + ", which is already in force");
        }
        row.setState(VersionState.PUBLISHED.name());
        row.setPublishedBy(publisher.id());
        row.setPublishedAt(Db.now(clock));
        row.store();
        Db.changed(dsl, clock, "shop", ref, row.getState(), publisher);
    }

    /** Any version, published or not, verified against its content hash. */
    public ShopDef version(DSLContext dsl, VersionRef ref) {
        return verified(dsl, row(dsl, ref));
    }

    /** The version of a shop in force: its highest published one. */
    public Optional<ShopDef> inForce(DSLContext dsl, String shopId) {
        Integer version = dsl.select(DSL.max(SHOP_VERSION.VERSION)).from(SHOP_VERSION)
                .where(SHOP_VERSION.SHOP_ID.eq(shopId).and(SHOP_VERSION.STATE.eq(VersionState.PUBLISHED.name())))
                .fetchOne(0, Integer.class);
        return version == null ? Optional.empty() : Optional.of(version(dsl, new VersionRef(shopId, version)));
    }

    /** Every shop in force, by ID. */
    public List<ShopDef> inForce(DSLContext dsl) {
        List<ShopDef> shops = new ArrayList<>();
        dsl.select(SHOP_VERSION.SHOP_ID, DSL.max(SHOP_VERSION.VERSION)).from(SHOP_VERSION)
                .where(SHOP_VERSION.STATE.eq(VersionState.PUBLISHED.name()))
                .groupBy(SHOP_VERSION.SHOP_ID)
                .orderBy(SHOP_VERSION.SHOP_ID)
                .forEach(r -> shops.add(version(dsl, new VersionRef(r.value1(), r.value2()))));
        return shops;
    }

    private static ShopDef verified(DSLContext dsl, ShopVersionRecord row) {
        ShopDef shop = ShopRows.read(dsl, row.getShopId(), row.getVersion());
        if (!shop.contentHash().equals(row.getContentHash())) {
            throw new IllegalStateException("Content hash mismatch for shop " + row.getShopId() + " v" + row.getVersion()
                    + ": stored " + row.getContentHash() + ", offers give " + shop.contentHash()
                    + ". The stored offers are not the ones that were imported");
        }
        return shop;
    }

    private static ShopVersionRecord row(DSLContext dsl, VersionRef ref) {
        ShopVersionRecord row = dsl.selectFrom(SHOP_VERSION)
                .where(SHOP_VERSION.SHOP_ID.eq(ref.id()), SHOP_VERSION.VERSION.eq(ref.version()))
                .fetchOne();
        if (row == null) {
            throw Db.notFound("shop version", ref);
        }
        return row;
    }

    private static void requireState(ShopVersionRecord row, VersionState state, String action) {
        if (!row.getState().equals(state.name())) {
            throw Db.conflict("shop " + row.getShopId() + " v" + row.getVersion() + " is " + row.getState()
                    + "; only a " + state + " version can be " + action);
        }
    }
}
