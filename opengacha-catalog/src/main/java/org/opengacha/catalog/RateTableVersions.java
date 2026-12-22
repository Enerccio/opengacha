package org.opengacha.catalog;

import org.opengacha.common.id.Actor;
import static org.opengacha.persistence.jooq.Tables.ITEM;
import static org.opengacha.persistence.jooq.Tables.RATE_TABLE_VERSION;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.InvalidConfigException;
import org.opengacha.config.ItemDef;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.PityChange;
import org.opengacha.config.PityDiff;
import org.opengacha.config.VersionRef;
import org.opengacha.persistence.jooq.tables.records.ItemRecord;
import org.opengacha.persistence.jooq.tables.records.RateTableVersionRecord;

/**
 * The lifecycle of rate table versions (design §9.1): DRAFT → APPROVED (by a second person) →
 * PUBLISHED, and loading published versions for pulls.
 *
 * <p>A published version is loaded from its snapshot and its content hash checked every time it
 * is read from the database; a mismatch means the stored rates are not the ones that were
 * published, and is a hard error. Verified versions are cached: they never change.
 */
public final class RateTableVersions {

    private final Clock clock;
    private final Map<VersionRef, PublishedTable> cache = new ConcurrentHashMap<>();

    public RateTableVersions(Clock clock) {
        this.clock = clock;
    }

    public VersionState state(DSLContext dsl, VersionRef ref) {
        return VersionState.valueOf(row(dsl, ref).getState());
    }

    /** Approves a draft. The approver must not be its author. */
    public void approve(DSLContext dsl, VersionRef ref, Actor approver) {
        RateTableVersionRecord row = row(dsl, ref);
        requireState(row, VersionState.DRAFT, "approved");
        if (row.getAuthoredBy().equals(approver.id())) {
            throw Db.forbidden("rate table " + ref + " was authored by " + approver + ", who cannot also approve it");
        }
        load(ref, row.getSnapshot(), row.getContentHash());
        row.setState(VersionState.APPROVED.name());
        row.setApprovedBy(approver.id());
        row.setApprovedAt(Db.now(clock));
        row.store();
        Db.changed(dsl, clock, "rate_table", ref, row.getState(), approver);
    }

    /** Sends an approved version back to draft. */
    public void reject(DSLContext dsl, VersionRef ref, Actor actor) {
        RateTableVersionRecord row = row(dsl, ref);
        requireState(row, VersionState.APPROVED, "rejected");
        row.setState(VersionState.DRAFT.name());
        row.setApprovedBy(null);
        row.setApprovedAt(null);
        row.store();
        Db.changed(dsl, clock, "rate_table", ref, row.getState(), actor);
    }

    /**
     * Publishes an approved version, freezing it. Compares it with the latest earlier published
     * version of the same table (design §9.3): changes that are unfavourable to players need a
     * {@code confirmation} saying why they are accepted.
     *
     * @return the changes against the previous version; empty for the first version
     */
    public PityDiff publish(DSLContext dsl, VersionRef ref, Actor publisher, @Nullable String confirmation) {
        RateTableVersionRecord row = row(dsl, ref);
        requireState(row, VersionState.APPROVED, "published");
        LoadedConfig snapshot = parse(ref, row.getSnapshot());
        ConfiguredTable table = verified(ref, snapshot, row.getContentHash());
        checkItems(dsl, ref, snapshot);

        RateTableVersionRecord previous = dsl.selectFrom(RATE_TABLE_VERSION)
                .where(RATE_TABLE_VERSION.RATE_TABLE_ID.eq(ref.id()),
                        RATE_TABLE_VERSION.VERSION.lt(ref.version()),
                        RATE_TABLE_VERSION.STATE.eq(VersionState.PUBLISHED.name()))
                .orderBy(RATE_TABLE_VERSION.VERSION.desc())
                .limit(1)
                .fetchOne();
        PityDiff diff = new PityDiff(List.of());
        if (previous != null) {
            VersionRef previousRef = new VersionRef(ref.id(), previous.getVersion());
            diff = PityDiff.compare(published(dsl, previousRef).table().table(), table.table());
            if (diff.requiresConfirmation() && (confirmation == null || confirmation.isBlank())) {
                throw Db.conflict("rate table " + ref + " is unfavourable to players compared with " + previousRef
                        + " and needs a confirmation", diff.unfavourable().stream().map(PityChange::toString).toList());
            }
        }
        row.setState(VersionState.PUBLISHED.name());
        row.setPublishedBy(publisher.id());
        row.setPublishedAt(Db.now(clock));
        row.setPityDiff(previous == null ? null : text(diff));
        row.setConfirmation(confirmation == null || confirmation.isBlank() ? null : confirmation.strip());
        row.store();
        Db.changed(dsl, clock, "rate_table", ref, row.getState(), publisher);
        return diff;
    }

    /** A published version, verified against its content hash. */
    public PublishedTable published(DSLContext dsl, VersionRef ref) {
        PublishedTable cached = cache.get(ref);
        if (cached != null) {
            return cached;
        }
        RateTableVersionRecord row = row(dsl, ref);
        if (!row.getState().equals(VersionState.PUBLISHED.name())) {
            throw Db.conflict("rate table " + ref + " is not published");
        }
        PublishedTable table = load(ref, row.getSnapshot(), row.getContentHash());
        cache.put(ref, table);
        return table;
    }

    /** Any version, published or not, for previews of drafts ("always compute"). */
    public PublishedTable preview(DSLContext dsl, VersionRef ref) {
        RateTableVersionRecord row = row(dsl, ref);
        return load(ref, row.getSnapshot(), row.getContentHash());
    }

    static String text(PityDiff diff) {
        return String.join("\n", diff.changes().stream().map(PityChange::toString).toList());
    }

    static PublishedTable load(VersionRef ref, String snapshot, String expectedHash) {
        LoadedConfig config = parse(ref, snapshot);
        return new PublishedTable(ref, verified(ref, config, expectedHash), config.itemCatalog());
    }

    private static LoadedConfig parse(VersionRef ref, String snapshot) {
        try {
            return ConfigLoader.load(new ConfigSource("rate table " + ref, snapshot));
        } catch (InvalidConfigException e) {
            throw new IllegalStateException("The stored snapshot of rate table " + ref + " does not load: " + e.getMessage(), e);
        }
    }

    private static ConfiguredTable verified(VersionRef ref, LoadedConfig config, String expectedHash) {
        ConfiguredTable table = config.rateTables().get(ref);
        if (table == null) {
            throw new IllegalStateException("The stored snapshot of rate table " + ref + " does not contain it");
        }
        if (!table.hash().equals(expectedHash)) {
            throw new IllegalStateException("Content hash mismatch for rate table " + ref + ": stored " + expectedHash
                    + ", snapshot gives " + table.hash() + ". The stored rates are not the ones that were published");
        }
        return table;
    }

    /** Every item of the snapshot must be in the catalog with the same category and rarity. */
    private static void checkItems(DSLContext dsl, VersionRef ref, LoadedConfig snapshot) {
        Map<String, ItemRecord> rows = dsl.selectFrom(ITEM)
                .where(ITEM.ITEM_ID.in(snapshot.items().keySet().stream().map(Object::toString).toList()))
                .fetchMap(ITEM.ITEM_ID);
        List<String> problems = new ArrayList<>();
        for (ItemDef item : snapshot.items().values()) {
            ItemRecord row = rows.get(item.id().value());
            if (row == null) {
                problems.add("item " + item.id() + " is not in the catalog");
            } else if (!row.getCategoryId().equals(item.category().value()) || row.getRarity() != item.rarity()) {
                problems.add("item " + item.id() + " is " + row.getCategoryId() + " rarity " + row.getRarity()
                        + " in the catalog, but " + item.category() + " rarity " + item.rarity() + " in the table");
            }
        }
        if (!problems.isEmpty()) {
            throw Db.conflict("rate table " + ref + " does not match the catalog", problems.stream().sorted().toList());
        }
    }

    private static RateTableVersionRecord row(DSLContext dsl, VersionRef ref) {
        RateTableVersionRecord row = dsl.selectFrom(RATE_TABLE_VERSION)
                .where(RATE_TABLE_VERSION.RATE_TABLE_ID.eq(ref.id()), RATE_TABLE_VERSION.VERSION.eq(ref.version()))
                .fetchOne();
        if (row == null) {
            throw Db.notFound("rate table version", ref);
        }
        return row;
    }

    private static void requireState(RateTableVersionRecord row, VersionState state, String action) {
        if (!row.getState().equals(state.name())) {
            throw Db.conflict("rate table " + row.getRateTableId() + " v" + row.getVersion() + " is "
                    + row.getState() + "; only a " + state + " version can be " + action);
        }
    }
}
