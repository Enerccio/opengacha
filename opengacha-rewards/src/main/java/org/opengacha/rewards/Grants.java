package org.opengacha.rewards;

import static org.opengacha.persistence.jooq.Tables.CURRENCY;
import static org.opengacha.persistence.jooq.Tables.GRANT_LINE;
import static org.opengacha.persistence.jooq.Tables.GRANT_RECORD;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE_RULE;
import static org.opengacha.persistence.jooq.Tables.ITEM;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.inventory.Inventory;
import org.opengacha.inventory.ItemAcquired;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.jooq.tables.records.GrantRecordRecord;
import org.opengacha.persistence.jooq.tables.records.GrantSourceRecord;
import org.opengacha.persistence.jooq.tables.records.GrantSourceRuleRecord;
import org.opengacha.wallet.Grant;
import org.opengacha.wallet.GrantResult;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Wallet;

/**
 * The one way currency and items enter an account from outside gameplay: promo codes, admin
 * grants, mail and compensation, events, other game services (design §11.4). Each grant source
 * has a policy, checked here, so no source can give more than it is allowed to.
 *
 * <ul>
 *   <li>Only what the source's policy allows, within its limits per grant and per player per day.
 *   <li>Above a source's approval threshold, a second person must approve.
 *   <li>Currency is always FREE: paid currency comes only from store purchases.
 *   <li>Idempotent per player, source and reference; audited with actor, approver and reason.
 * </ul>
 */
public final class Grants {

    private static final Duration DAY = Duration.ofHours(24);

    private final Clock clock;
    private final Wallet wallet;
    private final Inventory inventory;

    public Grants(Clock clock, Wallet wallet, Inventory inventory) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.wallet = Objects.requireNonNull(wallet, "wallet");
        this.inventory = Objects.requireNonNull(inventory, "inventory");
    }

    public GrantOutcome grant(PlayerTransaction tx, GrantRequest request) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        if (request.lines().isEmpty()) {
            throw new DomainException(new DomainError.Validation("lines", "A grant must give something"));
        }
        @Nullable GrantRecordRecord earlier = dsl.selectFrom(GRANT_RECORD)
                .where(GRANT_RECORD.PLAYER_ID.eq(player.value()),
                        GRANT_RECORD.SOURCE_ID.eq(request.source()),
                        GRANT_RECORD.SOURCE_REF.eq(request.sourceRef().value()))
                .fetchOne();
        if (earlier != null) {
            if (!lines(dsl, earlier.getGrantId()).equals(request.lines())) {
                throw new DomainException(new DomainError.Conflict("Grant " + request.source() + " " + request.sourceRef()
                        + " was already made with other contents"));
            }
            return new GrantOutcome(earlier.getGrantId(), true, List.of(), List.of());
        }

        checkPolicy(dsl, player, request);

        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        long grantId = dsl.insertInto(GRANT_RECORD)
                .set(GRANT_RECORD.PLAYER_ID, player.value())
                .set(GRANT_RECORD.REGION_ID, (short) player.region().value())
                .set(GRANT_RECORD.SOURCE_ID, request.source())
                .set(GRANT_RECORD.SOURCE_REF, request.sourceRef().value())
                .set(GRANT_RECORD.ACTOR, request.actor().id())
                .set(GRANT_RECORD.APPROVED_BY, request.approvedBy() == null ? null : request.approvedBy().id())
                .set(GRANT_RECORD.REASON, blankToNull(request.reason()))
                .set(GRANT_RECORD.TICKET_REF, blankToNull(request.ticketRef()))
                .set(GRANT_RECORD.CREATED_AT, now)
                .returningResult(GRANT_RECORD.GRANT_ID)
                .fetchSingle()
                .value1();
        int lineNo = 0;
        for (GrantLine line : request.lines()) {
            var insert = dsl.insertInto(GRANT_LINE)
                    .set(GRANT_LINE.GRANT_ID, grantId)
                    .set(GRANT_LINE.LINE_NO, ++lineNo);
            switch (line) {
                case GrantLine.Currency c -> insert.set(GRANT_LINE.CURRENCY_ID, c.currency().value()).set(GRANT_LINE.AMOUNT, c.amount()).execute();
                case GrantLine.Item i -> insert.set(GRANT_LINE.ITEM_ID, i.item().value()).set(GRANT_LINE.AMOUNT, (long) i.copies()).execute();
            }
        }

        SourceType type = SourceType.valueOf(type(request.source()).toUpperCase(Locale.ROOT));
        SourceRef ref = new SourceRef("grant:" + grantId);
        Map<CurrencyId, Long> currencies = new LinkedHashMap<>();
        List<GrantLine.Item> items = new ArrayList<>();
        for (GrantLine line : request.lines()) {
            switch (line) {
                case GrantLine.Currency c -> currencies.merge(c.currency(), c.amount(), Math::addExact);
                case GrantLine.Item i -> items.add(i);
            }
        }
        List<GrantResult> granted = new ArrayList<>();
        currencies.forEach((currency, amount) -> granted.add(wallet.grant(tx, Grant.free(currency, amount, type, ref))));
        List<ItemAcquired> acquired = new ArrayList<>();
        for (GrantLine.Item item : items) {
            for (int copy = 0; copy < item.copies(); copy++) {
                acquired.add(inventory.acquire(tx, item.item(), type, ref));
            }
        }
        Events event = Events.of(clock, "grant_made").player(tx).ref(grantId).with("source", request.source()).with("source_ref", request.sourceRef())
                .with("approved_by", request.approvedBy()).with("items", Db.items(request.lines()));
        (type(request.source()).equals("admin_grant") ? event.audit(request.actor()) : event.by(request.actor())).record(dsl);
        return new GrantOutcome(grantId, false, granted, acquired);
    }

    /**
     * Checks lines that will be granted later, when a player claims them: the source may grant them,
     * within its limits per grant and with approval if they need it, and they exist. Limits per day
     * depend on the player and are checked when they are granted.
     */
    public void check(DSLContext dsl, GrantRequest request) {
        for (GrantLine line : request.lines()) {
            boolean known = switch (line) {
                case GrantLine.Currency c -> dsl.fetchExists(CURRENCY, CURRENCY.CURRENCY_ID.eq(c.currency().value()), CURRENCY.DEPRECATED_AT.isNull());
                case GrantLine.Item i -> dsl.fetchExists(ITEM, ITEM.ITEM_ID.eq(i.item().value()), ITEM.DEPRECATED_AT.isNull());
            };
            if (!known) {
                throw new DomainException(new DomainError.Conflict("Unknown " + describe(line)));
            }
        }
        checkPolicy(dsl, null, request);
    }

    /** @param player whose daily limits count; null to leave them out */
    private void checkPolicy(DSLContext dsl, @Nullable PlayerId player, GrantRequest request) {
        String source = request.source();
        @Nullable GrantSourceRecord row = dsl.selectFrom(GRANT_SOURCE).where(GRANT_SOURCE.SOURCE_ID.eq(source)).fetchOne();
        if (row == null) {
            throw new DomainException(new DomainError.NotFound("grant source", source));
        }
        if (row.getDeprecatedAt() != null) {
            throw forbidden("Grant source " + source + " is no longer in use");
        }
        for (String field : row.getRequires()) {
            String value = field.equals("reason") ? request.reason() : field.equals("ticket_ref") ? request.ticketRef() : "";
            if (blankToNull(value) == null) {
                throw new DomainException(new DomainError.Validation(field, "Required by grant source " + source));
            }
        }
        List<GrantSourceRuleRecord> rules = dsl.selectFrom(GRANT_SOURCE_RULE)
                .where(GRANT_SOURCE_RULE.SOURCE_ID.eq(source))
                .orderBy(GRANT_SOURCE_RULE.SUBJECT)
                .fetch();
        for (GrantLine line : request.lines()) {
            if (rules.stream().noneMatch(rule -> line.quantityOf(rule.getSubject()) > 0)) {
                throw forbidden("Grant source " + source + " may not grant " + describe(line));
            }
        }
        if (request.approvedBy() != null && request.approvedBy().equals(request.actor())) {
            throw forbidden("A grant cannot be approved by the person who makes it");
        }
        List<GrantLine> today = null;
        for (GrantSourceRuleRecord rule : rules) {
            String subject = rule.getSubject();
            long quantity = request.lines().stream().mapToLong(line -> line.quantityOf(subject)).sum();
            if (quantity == 0) {
                continue;
            }
            Long perGrant = rule.getMaxPerGrant();
            if (perGrant != null && quantity > perGrant) {
                throw forbidden("Grant source " + source + " grants at most " + perGrant + " of " + subject
                        + " at a time; this grant has " + quantity);
            }
            Long approval = rule.getApprovalAbove();
            if (approval != null && quantity > approval && request.approvedBy() == null) {
                throw forbidden("Granting more than " + approval + " of " + subject + " from " + source
                        + " needs a second person's approval");
            }
            Long perDay = rule.getMaxPerDay();
            if (perDay != null && player != null) {
                if (today == null) {
                    today = linesSince(dsl, player, source);
                }
                long already = today.stream().mapToLong(line -> line.quantityOf(subject)).sum();
                if (already + quantity > perDay) {
                    throw forbidden("Grant source " + source + " grants at most " + perDay + " of " + subject
                            + " per player in 24 hours; " + already + " already granted");
                }
            }
        }
    }

    /** What this source granted the player in the last 24 hours. */
    private List<GrantLine> linesSince(DSLContext dsl, PlayerId player, String source) {
        OffsetDateTime since = OffsetDateTime.ofInstant(clock.instant().minus(DAY), ZoneOffset.UTC);
        return dsl.select(GRANT_LINE.CURRENCY_ID, GRANT_LINE.ITEM_ID, GRANT_LINE.AMOUNT)
                .from(GRANT_LINE).join(GRANT_RECORD).on(GRANT_RECORD.GRANT_ID.eq(GRANT_LINE.GRANT_ID))
                .where(GRANT_RECORD.PLAYER_ID.eq(player.value()),
                        GRANT_RECORD.SOURCE_ID.eq(source),
                        GRANT_RECORD.CREATED_AT.gt(since))
                .fetch(row -> line(row.value1(), row.value2(), row.value3()));
    }

    private static List<GrantLine> lines(DSLContext dsl, long grantId) {
        return dsl.select(GRANT_LINE.CURRENCY_ID, GRANT_LINE.ITEM_ID, GRANT_LINE.AMOUNT)
                .from(GRANT_LINE)
                .where(GRANT_LINE.GRANT_ID.eq(grantId))
                .orderBy(GRANT_LINE.LINE_NO)
                .fetch(row -> line(row.value1(), row.value2(), row.value3()));
    }

    private static GrantLine line(@Nullable String currency, @Nullable String item, long amount) {
        return currency != null
                ? new GrantLine.Currency(new CurrencyId(currency), amount)
                : new GrantLine.Item(new ItemId(Objects.requireNonNull(item)), Math.toIntExact(amount));
    }

    private static String describe(GrantLine line) {
        return switch (line) {
            case GrantLine.Currency c -> "currency " + c.currency();
            case GrantLine.Item i -> "item " + i.item();
        };
    }

    private static String type(String source) {
        int colon = source.indexOf(':');
        return colon < 0 ? source : source.substring(0, colon);
    }

    private static @Nullable String blankToNull(@Nullable String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    private static DomainException forbidden(String message) {
        return new DomainException(new DomainError.Forbidden(message));
    }
}
