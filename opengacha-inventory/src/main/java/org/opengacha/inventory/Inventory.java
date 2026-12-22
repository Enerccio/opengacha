package org.opengacha.inventory;

import static org.opengacha.persistence.jooq.Tables.ACQUISITION;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULE;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULES_VERSION;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULE_GRANT;
import static org.opengacha.persistence.jooq.Tables.CATEGORY;
import static org.opengacha.persistence.jooq.Tables.INVENTORY_ITEM;
import static org.opengacha.persistence.jooq.Tables.ITEM;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jooq.DSLContext;
import org.jooq.Record1;
import org.jooq.Record2;
import org.jooq.impl.DSL;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.jooq.tables.records.AcquisitionRuleRecord;
import org.opengacha.wallet.Grant;
import org.opengacha.wallet.GrantResult;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Wallet;

/**
 * A player's items. Every item a player receives, from any source, goes through
 * {@link #acquire}, so a copy beyond the maximum converts the same way whether it came from a
 * pull, a shop or mail (design §8.4).
 *
 * <p>{@code acquire} writes at once, in the caller's transaction, under the player's lock: within
 * one ten-pull the second copy of an item is already a duplicate.
 */
public final class Inventory {

    private final Clock clock;
    private final Wallet wallet;

    public Inventory(Clock clock, Wallet wallet) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.wallet = Objects.requireNonNull(wallet, "wallet");
    }

    /**
     * Gives the player one copy of an item, under the acquisition rules in force for its category:
     * the first copy is {@code NEW}, later ones are {@code DUPLICATE} (granting {@code
     * on_duplicate}), and copies beyond {@code max_copies} are {@code MAXED_CONVERTED}: not kept,
     * granting {@code on_maxed} instead. Currency is granted as FREE {@code ACQUISITION} lots.
     *
     * <p>Not idempotent by itself: callers make the whole operation idempotent (the pull's
     * idempotency key, the grant record), since one source may legitimately give several copies.
     *
     * @param sourceType what caused it, such as a pull or a grant
     * @param sourceRef the cause, such as the pull ID
     */
    public ItemAcquired acquire(PlayerTransaction tx, ItemId item, SourceType sourceType, SourceRef sourceRef) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        @Nullable Record2<Short, String> itemRow = dsl.select(ITEM.RARITY, CATEGORY.ACQUISITION)
                .from(ITEM).join(CATEGORY).on(CATEGORY.CATEGORY_ID.eq(ITEM.CATEGORY_ID))
                .where(ITEM.ITEM_ID.eq(item.value()))
                .fetchOne();
        if (itemRow == null) {
            throw new DomainException(new DomainError.NotFound("item", item.value()));
        }
        String rulesId = itemRow.value2();
        if (rulesId == null) {
            throw new DomainException(new DomainError.Conflict("Item " + item + " is in a category without acquisition rules"));
        }
        Integer version = dsl.select(DSL.max(ACQUISITION_RULES_VERSION.VERSION))
                .from(ACQUISITION_RULES_VERSION)
                .where(ACQUISITION_RULES_VERSION.RULES_ID.eq(rulesId))
                .fetchOne(0, Integer.class);
        if (version == null) {
            throw new DomainException(new DomainError.Conflict("Acquisition rules " + rulesId + " have not been imported"));
        }
        @Nullable AcquisitionRuleRecord rule = rule(dsl, rulesId, version, "item:" + item);
        if (rule == null) {
            rule = rule(dsl, rulesId, version, "rarity:" + itemRow.value1());
        }
        if (rule == null) {
            throw new DomainException(new DomainError.Conflict(
                    "Acquisition rules " + rulesId + " v" + version + " have no rule for " + item));
        }

        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        @Nullable Record1<Integer> owned = dsl.select(INVENTORY_ITEM.COPIES).from(INVENTORY_ITEM)
                .where(INVENTORY_ITEM.PLAYER_ID.eq(player.value()), INVENTORY_ITEM.ITEM_ID.eq(item.value()))
                .fetchOne();
        int before = owned == null ? 0 : owned.value1();
        Integer max = rule.getMaxCopies();
        AcquisitionOutcome outcome = before == 0 ? AcquisitionOutcome.NEW
                : max != null && before >= max ? AcquisitionOutcome.MAXED_CONVERTED
                : AcquisitionOutcome.DUPLICATE;
        int after = outcome == AcquisitionOutcome.MAXED_CONVERTED ? before : Math.addExact(before, 1);
        if (outcome == AcquisitionOutcome.NEW) {
            dsl.insertInto(INVENTORY_ITEM)
                    .set(INVENTORY_ITEM.PLAYER_ID, player.value())
                    .set(INVENTORY_ITEM.REGION_ID, (short) player.region().value())
                    .set(INVENTORY_ITEM.ITEM_ID, item.value())
                    .set(INVENTORY_ITEM.COPIES, after)
                    .set(INVENTORY_ITEM.FIRST_ACQUIRED_AT, now)
                    .set(INVENTORY_ITEM.UPDATED_AT, now)
                    .execute();
        } else if (after != before) {
            dsl.update(INVENTORY_ITEM)
                    .set(INVENTORY_ITEM.COPIES, after)
                    .set(INVENTORY_ITEM.UPDATED_AT, now)
                    .where(INVENTORY_ITEM.PLAYER_ID.eq(player.value()), INVENTORY_ITEM.ITEM_ID.eq(item.value()))
                    .execute();
        }
        long acquisitionId = dsl.insertInto(ACQUISITION)
                .set(ACQUISITION.PLAYER_ID, player.value())
                .set(ACQUISITION.REGION_ID, (short) player.region().value())
                .set(ACQUISITION.ITEM_ID, item.value())
                .set(ACQUISITION.SOURCE_TYPE, sourceType.name())
                .set(ACQUISITION.SOURCE_REF, sourceRef.value())
                .set(ACQUISITION.OUTCOME, outcome.name())
                .set(ACQUISITION.COPIES_BEFORE, before)
                .set(ACQUISITION.COPIES_AFTER, after)
                .set(ACQUISITION.RULES_ID, rulesId)
                .set(ACQUISITION.RULES_VERSION, version)
                .set(ACQUISITION.CREATED_AT, now)
                .returningResult(ACQUISITION.ACQUISITION_ID)
                .fetchSingle()
                .value1();

        List<GrantResult> grants = new ArrayList<>();
        if (outcome != AcquisitionOutcome.NEW) {
            SourceRef ref = new SourceRef("acquisition:" + acquisitionId);
            for (var grant : dsl.select(ACQUISITION_RULE_GRANT.CURRENCY_ID, ACQUISITION_RULE_GRANT.AMOUNT)
                    .from(ACQUISITION_RULE_GRANT)
                    .where(ACQUISITION_RULE_GRANT.RULES_ID.eq(rulesId),
                            ACQUISITION_RULE_GRANT.VERSION.eq(version),
                            ACQUISITION_RULE_GRANT.SUBJECT.eq(rule.getSubject()),
                            ACQUISITION_RULE_GRANT.OUTCOME.eq(outcome.name()))
                    .orderBy(ACQUISITION_RULE_GRANT.CURRENCY_ID)
                    .fetch()) {
                grants.add(wallet.grant(tx, Grant.free(new CurrencyId(grant.value1()), grant.value2(), SourceType.ACQUISITION, ref)));
            }
        }
        Events.of(clock, "item_acquired").player(tx).ref(acquisitionId).with("item", item).with("outcome", outcome).with("copies", after)
                .with("source_type", sourceType).with("source_ref", sourceRef).record(dsl);
        return new ItemAcquired(acquisitionId, item, outcome, before, after, rulesId, version, grants);
    }

    private static @Nullable AcquisitionRuleRecord rule(DSLContext dsl, String rulesId, int version, String subject) {
        return dsl.selectFrom(ACQUISITION_RULE)
                .where(ACQUISITION_RULE.RULES_ID.eq(rulesId),
                        ACQUISITION_RULE.VERSION.eq(version),
                        ACQUISITION_RULE.SUBJECT.eq(subject))
                .fetchOne();
    }

    /**
     * Whether items of this item's category go into inventories at all. A category without
     * acquisition rules, such as an empty "nothing" result, is never acquired.
     */
    public boolean acquirable(DSLContext dsl, ItemId item) {
        String rules = dsl.select(CATEGORY.ACQUISITION)
                .from(ITEM).join(CATEGORY).on(CATEGORY.CATEGORY_ID.eq(ITEM.CATEGORY_ID))
                .where(ITEM.ITEM_ID.eq(item.value()))
                .fetchOne(CATEGORY.ACQUISITION);
        return rules != null;
    }

    /** How many copies of the item the player has; 0 if none. */
    public int copies(DSLContext dsl, PlayerId player, ItemId item) {
        Integer copies = dsl.select(INVENTORY_ITEM.COPIES).from(INVENTORY_ITEM)
                .where(INVENTORY_ITEM.PLAYER_ID.eq(player.value()), INVENTORY_ITEM.ITEM_ID.eq(item.value()))
                .fetchOne(INVENTORY_ITEM.COPIES);
        return copies == null ? 0 : copies;
    }

    /** The player's items, by category, then rarity (highest first), then ID. */
    public List<OwnedItem> items(DSLContext dsl, PlayerId player) {
        return dsl.select(INVENTORY_ITEM.ITEM_ID, ITEM.CATEGORY_ID, ITEM.RARITY, INVENTORY_ITEM.COPIES, INVENTORY_ITEM.FIRST_ACQUIRED_AT)
                .from(INVENTORY_ITEM).join(ITEM).on(ITEM.ITEM_ID.eq(INVENTORY_ITEM.ITEM_ID))
                .where(INVENTORY_ITEM.PLAYER_ID.eq(player.value()))
                .orderBy(ITEM.CATEGORY_ID, ITEM.RARITY.desc(), INVENTORY_ITEM.ITEM_ID)
                .fetch(row -> new OwnedItem(new ItemId(row.value1()), row.value2(), row.value3(), row.value4(),
                        row.value5().toInstant()));
    }
}
