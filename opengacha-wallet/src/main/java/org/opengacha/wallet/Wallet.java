package org.opengacha.wallet;

import static org.opengacha.persistence.jooq.Tables.BALANCE;
import static org.opengacha.persistence.jooq.Tables.CURRENCY;
import static org.opengacha.persistence.jooq.Tables.CURRENCY_LOT;
import static org.opengacha.persistence.jooq.Tables.CURRENCY_SCOPE_END;
import static org.opengacha.persistence.jooq.Tables.DEBT;
import static org.opengacha.persistence.jooq.Tables.LEDGER;
import static org.opengacha.persistence.jooq.Tables.LOT_CONSUMPTION;
import static org.opengacha.persistence.jooq.Tables.PLAYER;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.FundingSource;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.id.TxnId;
import org.opengacha.common.random.RandomSource;
import org.opengacha.common.value.Amount;
import org.opengacha.common.value.Money;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.jooq.tables.records.CurrencyLotRecord;
import org.opengacha.persistence.jooq.tables.records.CurrencyRecord;
import org.opengacha.persistence.jooq.tables.records.DebtRecord;
import org.opengacha.persistence.jooq.tables.records.LedgerRecord;

/**
 * A player's currencies (design §5.1, §5.2, §8.1): grants, spends, expiry and scope end. Every
 * change writes a ledger entry, updates the cached balance and creates or drains lots, in the
 * caller's transaction, which holds the player's lock.
 *
 * <p>Invariant: for every player and currency, the lots' remaining amounts, the cached balance and
 * the sum of ledger deltas are equal. {@link Reconciliation} checks it.
 */
public final class Wallet {

    private static final SourceRef EXPIRY_REF = new SourceRef("lot-expiry");

    private final Clock clock;
    private final RandomSource random;

    public Wallet(Clock clock, RandomSource random) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.random = Objects.requireNonNull(random, "random");
    }

    // ---------------------------------------------------------------- grants

    /**
     * Credits currency. Idempotent per source: if this source type and reference already granted
     * the currency to the player, nothing changes and the earlier result is returned with
     * {@code replayed} set. Above the currency's cap, the excess is converted or discarded as its
     * {@code on_overflow} says, and recorded on the grant's ledger entry.
     */
    public GrantResult grant(PlayerTransaction tx, Grant grant) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        LedgerRecord earlier = dsl.selectFrom(LEDGER)
                .where(LEDGER.PLAYER_ID.eq(player.value()),
                        LEDGER.CURRENCY_ID.eq(grant.currency().value()),
                        LEDGER.REASON.eq(LedgerReason.GRANT.name()),
                        LEDGER.SOURCE_TYPE.eq(grant.sourceType().name()),
                        LEDGER.SOURCE_REF.eq(grant.sourceRef().value()))
                .fetchOne();
        if (earlier != null) {
            List<LedgerEntry> entries = dsl.selectFrom(LEDGER)
                    .where(LEDGER.TXN_ID.eq(earlier.getTxnId()))
                    .orderBy(LEDGER.ENTRY_ID)
                    .fetch(Wallet::entry);
            return new GrantResult(new TxnId(earlier.getTxnId()), entries, Amount.ZERO, true);
        }
        CurrencyRules rules = rules(dsl, grant.currency());
        if (rules.deprecated()) {
            throw new DomainException(new DomainError.Conflict("Currency " + rules.id() + " is no longer in the catalog"));
        }
        if (grant.kind() == LotKind.PAID && !rules.premium()) {
            throw new DomainException(new DomainError.Validation("kind", "Only a premium currency can be paid; "
                    + rules.id() + " is " + rules.kind().toLowerCase(Locale.ROOT)));
        }
        if (!rules.global() && scopeEnded(dsl, rules.id(), player.region())) {
            throw new DomainException(new DomainError.Conflict("The scope of currency " + rules.id() + " has ended"));
        }
        TxnId txn = TxnId.next(clock, random);
        List<LedgerEntry> entries = new ArrayList<>();
        credit(dsl, player, txn, clock.instant(), rules, grant, LedgerReason.GRANT, entries);
        long debtPaid = payDebt(dsl, player, rules, grant.sourceRef(), clock.instant());
        for (LedgerEntry conversion : entries.subList(1, entries.size())) {
            payDebt(dsl, player, rules(dsl, conversion.currency()), grant.sourceRef(), clock.instant());
        }
        return new GrantResult(txn, entries, new Amount(debtPaid), false);
    }

    private void credit(DSLContext dsl, PlayerId player, TxnId txn, Instant now, CurrencyRules rules, Grant grant,
            LedgerReason reason, List<LedgerEntry> entries) {
        long balance = balance(dsl, player, rules.id());
        long amount = grant.amount().value();
        long accepted = amount;
        Long cap = rules.cap();
        if (cap != null && balance + amount > cap) {
            accepted = Math.max(0, cap - balance);
        }
        long overflow = amount - accepted;
        if (accepted > 0) {
            insertLot(dsl, player, txn, now, grant, accepted);
        }
        long after = balance + accepted;
        setBalance(dsl, player, rules.id(), after, now);
        OverflowAction action = overflow == 0 ? null : rules.overflow() != null ? OverflowAction.CONVERT : OverflowAction.DISCARD;
        entries.add(ledger(dsl, txn, player, rules.id(), accepted, after, reason, grant.sourceType(), grant.sourceRef(),
                overflow == 0 ? null : overflow, action, now));
        CurrencyRules.Conversion conversion = rules.overflow();
        if (overflow > 0 && conversion != null) {
            long units = conversion.convert(overflow);
            if (units > 0) {
                CurrencyRules target = rules(dsl, conversion.to());
                credit(dsl, player, txn, now, target,
                        Grant.free(target.id(), units, SourceType.OVERFLOW_CONVERSION, grant.sourceRef()),
                        LedgerReason.CONVERSION, entries);
            }
        }
    }

    private static void insertLot(DSLContext dsl, PlayerId player, TxnId txn, Instant now, Grant grant, long amount) {
        String accountClass = dsl.select(PLAYER.ACCOUNT_CLASS).from(PLAYER)
                .where(PLAYER.PLAYER_ID.eq(player.value()))
                .fetchSingle(PLAYER.ACCOUNT_CLASS);
        CurrencyLotRecord lot = dsl.newRecord(CURRENCY_LOT);
        lot.setTxnId(txn.value());
        lot.setPlayerId(player.value());
        lot.setRegionId((short) player.region().value());
        lot.setCurrencyId(grant.currency().value());
        lot.setKind(grant.kind().name());
        lot.setGrantClass("PLAYER".equals(accountClass) ? "PLAYER" : "INTERNAL");
        lot.setSourceType(grant.sourceType().name());
        lot.setSourceRef(grant.sourceRef().value());
        lot.setPlatform(grant.platform().name());
        Money unitValue = grant.unitValue();
        if (unitValue != null) {
            lot.setUnitValueMinor(unitValue.minorUnits());
            lot.setUnitValueCurrency(unitValue.currency().getCurrencyCode());
        }
        lot.setGrantedAt(at(now));
        lot.setExpiresAt(grant.expiresAt() == null ? null : at(grant.expiresAt()));
        lot.setOriginal(amount);
        lot.setRemaining(amount);
        lot.insert();
    }

    // ---------------------------------------------------------------- spends

    /**
     * Debits currency from the player's lots in the currency's spend order, skipping expired lots
     * and lots the restriction excludes.
     *
     * @throws DomainException with {@link DomainError.InsufficientFunds} if the usable lots hold
     *     less than the amount
     */
    public SpendResult spend(PlayerTransaction tx, Spend spend) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        CurrencyRules rules = rules(dsl, spend.currency());
        if (rules.premium()) {
            requireNoDebt(tx, DebtBlock.SPEND_PREMIUM);
        }
        Instant now = clock.instant();
        List<CurrencyLotRecord> lots = dsl.selectFrom(CURRENCY_LOT)
                .where(CURRENCY_LOT.PLAYER_ID.eq(player.value()),
                        CURRENCY_LOT.CURRENCY_ID.eq(rules.id().value()),
                        CURRENCY_LOT.REMAINING.gt(0L),
                        CURRENCY_LOT.EXPIRES_AT.isNull().or(CURRENCY_LOT.EXPIRES_AT.gt(at(now))))
                .fetch()
                .stream()
                .filter(lot -> spend.restriction().allows(LotKind.valueOf(lot.getKind())))
                .sorted(spendOrder(rules.spendOrder()))
                .toList();
        long available = lots.stream().mapToLong(CurrencyLotRecord::getRemaining).sum();
        long amount = spend.amount().value();
        if (available < amount) {
            throw new DomainException(new DomainError.InsufficientFunds(rules.id(), spend.amount(), new Amount(available)));
        }
        TxnId txn = TxnId.next(clock, random);
        List<Draw> draws = new ArrayList<>();
        long need = amount;
        for (CurrencyLotRecord lot : lots) {
            if (need == 0) {
                break;
            }
            long take = Math.min(need, lot.getRemaining());
            draws.add(draw(dsl, txn, lot, take));
            need -= take;
        }
        long after = balance(dsl, player, rules.id()) - amount;
        setBalance(dsl, player, rules.id(), after, now);
        LedgerEntry entry = ledger(dsl, txn, player, rules.id(), -amount, after, LedgerReason.SPEND,
                spend.sourceType(), spend.sourceRef(), null, null, now);
        return new SpendResult(txn, entry, draws, funding(rules, draws));
    }

    /** Lots in the order a spend takes them: by group as configured, then by expiry, then oldest first. */
    static Comparator<CurrencyLotRecord> spendOrder(List<String> order) {
        return Comparator.<CurrencyLotRecord>comparingInt(lot -> order.indexOf(group(lot)))
                .thenComparing(CurrencyLotRecord::getExpiresAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(CurrencyLotRecord::getLotId);
    }

    private static String group(CurrencyLotRecord lot) {
        if (lot.getKind().equals(LotKind.PAID.name())) {
            return "PAID";
        }
        return lot.getExpiresAt() == null ? "FREE" : "FREE_EXPIRING";
    }

    private static Draw draw(DSLContext dsl, TxnId txn, CurrencyLotRecord lot, long take) {
        lot.setRemaining(lot.getRemaining() - take);
        lot.update();
        dsl.insertInto(LOT_CONSUMPTION)
                .set(LOT_CONSUMPTION.TXN_ID, txn.value())
                .set(LOT_CONSUMPTION.LOT_ID, lot.getLotId())
                .set(LOT_CONSUMPTION.AMOUNT, take)
                .execute();
        Money unitValue = lot.getUnitValueMinor() == null ? null : Money.of(lot.getUnitValueMinor(), lot.getUnitValueCurrency());
        return new Draw(lot.getLotId(), LotKind.valueOf(lot.getKind()), Platform.valueOf(lot.getPlatform()), unitValue,
                new Amount(take));
    }

    private static List<FundingShare> funding(CurrencyRules rules, List<Draw> draws) {
        List<FundingShare> shares = new ArrayList<>();
        for (Draw draw : draws) {
            FundingSource source = new FundingSource(rules.premium()
                    ? rules.id().value() + "_" + draw.kind().name().toLowerCase(Locale.ROOT)
                    : rules.id().value());
            if (!shares.isEmpty() && shares.getLast().source().equals(source)) {
                FundingShare last = shares.removeLast();
                shares.add(new FundingShare(source, last.amount().plus(draw.amount())));
            } else {
                shares.add(new FundingShare(source, draw.amount()));
            }
        }
        return shares;
    }

    // ---------------------------------------------------------------- refunds and debt

    /**
     * Takes back what a refunded purchase granted: removes what is left of its lots, and reports
     * what was already spent. It makes no debt; {@link #addDebt} does. Call it once per purchase.
     *
     * @param grants the source references of the purchase's grants
     * @param refund what the removal's ledger entries refer to
     */
    public RefundResult refund(PlayerTransaction tx, List<SourceRef> grants, SourceRef refund) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        Instant now = clock.instant();
        Map<String, List<CurrencyLotRecord>> byCurrency = new TreeMap<>();
        dsl.selectFrom(CURRENCY_LOT)
                .where(CURRENCY_LOT.PLAYER_ID.eq(player.value()),
                        CURRENCY_LOT.SOURCE_TYPE.in(SourceType.IAP.name(), SourceType.OVERFLOW_CONVERSION.name()),
                        CURRENCY_LOT.SOURCE_REF.in(grants.stream().map(SourceRef::value).toList()))
                .orderBy(CURRENCY_LOT.LOT_ID)
                .fetch()
                .forEach(lot -> byCurrency.computeIfAbsent(lot.getCurrencyId(), key -> new ArrayList<>()).add(lot));
        TxnId txn = TxnId.next(clock, random);
        List<RefundResult.Line> lines = new ArrayList<>();
        boolean coveredDebt = false;
        for (Map.Entry<String, List<CurrencyLotRecord>> entry : byCurrency.entrySet()) {
            CurrencyId currency = new CurrencyId(entry.getKey());
            long spent = 0;
            for (var use : dsl.select(LEDGER.SOURCE_TYPE, LEDGER.REASON, LOT_CONSUMPTION.AMOUNT)
                    .from(LOT_CONSUMPTION)
                    .join(LEDGER).on(LEDGER.TXN_ID.eq(LOT_CONSUMPTION.TXN_ID), LEDGER.CURRENCY_ID.eq(currency.value()), LEDGER.DELTA.lt(0L))
                    .where(LOT_CONSUMPTION.LOT_ID.in(entry.getValue().stream().map(CurrencyLotRecord::getLotId).toList()))
                    .fetch()) {
                if (use.value2().equals(LedgerReason.SPEND.name())) {
                    spent += use.value3();
                    coveredDebt |= use.value1().equals(SourceType.DEBT.name());
                }
            }
            long removed = drain(dsl, txn, entry.getValue().stream().filter(lot -> lot.getRemaining() > 0).toList());
            if (removed > 0) {
                long after = balance(dsl, player, currency) - removed;
                setBalance(dsl, player, currency, after, now);
                ledger(dsl, txn, player, currency, -removed, after, LedgerReason.REFUND, SourceType.REFUND_REVERSAL, refund,
                        null, null, now);
            }
            lines.add(new RefundResult.Line(currency, removed, spent));
        }
        return new RefundResult(lines, coveredDebt);
    }

    /**
     * Puts the player in debt, then pays it down at once from currency they still hold, as the
     * terms allow. The terms replace those of an open debt in the same currency.
     *
     * @return what is still owed in the currency; no debt is made in one that can no longer be
     *     earned or bought, since it could never be covered
     */
    public Amount addDebt(PlayerTransaction tx, CurrencyId currency, long amount, DebtTerms terms, SourceRef refund) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        CurrencyRules rules = rules(dsl, currency);
        if (rules.deprecated() || (!rules.global() && scopeEnded(dsl, currency, player.region()))) {
            return Amount.ZERO;
        }
        Instant now = clock.instant();
        long before = owed(dsl, player, currency);
        long owed = Math.addExact(before, new Amount(amount).value());
        String[] coveredBy = terms.coveredBy().stream().map(Enum::name).sorted().toArray(String[]::new);
        String[] blocks = terms.blocks().stream().map(Enum::name).sorted().toArray(String[]::new);
        dsl.insertInto(DEBT)
                .set(DEBT.PLAYER_ID, player.value())
                .set(DEBT.REGION_ID, (short) player.region().value())
                .set(DEBT.CURRENCY_ID, currency.value())
                .set(DEBT.OWED, owed)
                .set(DEBT.COVERED_BY, coveredBy)
                .set(DEBT.BLOCKS, blocks)
                .set(DEBT.SINCE, at(now))
                .set(DEBT.UPDATED_AT, at(now))
                .onConflict(DEBT.PLAYER_ID, DEBT.CURRENCY_ID)
                .doUpdate()
                .set(DEBT.OWED, owed)
                .set(DEBT.COVERED_BY, coveredBy)
                .set(DEBT.BLOCKS, blocks)
                .set(DEBT.SINCE, org.jooq.impl.DSL.when(DEBT.OWED.eq(0L), at(now)).otherwise(DEBT.SINCE))
                .set(DEBT.UPDATED_AT, at(now))
                .execute();
        payDebt(dsl, player, rules, refund, now);
        return new Amount(owed(dsl, player, currency));
    }

    /** Spends usable lots of the kinds that cover the player's debt in the currency, if there is one. */
    private long payDebt(DSLContext dsl, PlayerId player, CurrencyRules rules, SourceRef ref, Instant now) {
        DebtRecord debt = dsl.selectFrom(DEBT)
                .where(DEBT.PLAYER_ID.eq(player.value()), DEBT.CURRENCY_ID.eq(rules.id().value()), DEBT.OWED.gt(0L))
                .fetchOne();
        if (debt == null) {
            return 0;
        }
        List<CurrencyLotRecord> lots = dsl.selectFrom(CURRENCY_LOT)
                .where(CURRENCY_LOT.PLAYER_ID.eq(player.value()),
                        CURRENCY_LOT.CURRENCY_ID.eq(rules.id().value()),
                        CURRENCY_LOT.REMAINING.gt(0L),
                        CURRENCY_LOT.KIND.in(debt.getCoveredBy()),
                        CURRENCY_LOT.EXPIRES_AT.isNull().or(CURRENCY_LOT.EXPIRES_AT.gt(at(now))))
                .fetch().stream().sorted(spendOrder(rules.spendOrder())).toList();
        TxnId txn = TxnId.next(clock, random);
        long need = debt.getOwed();
        for (CurrencyLotRecord lot : lots) {
            if (need == 0) {
                break;
            }
            long take = Math.min(need, lot.getRemaining());
            draw(dsl, txn, lot, take);
            need -= take;
        }
        long paid = debt.getOwed() - need;
        if (paid == 0) {
            return 0;
        }
        debt.setOwed(need);
        debt.setUpdatedAt(at(now));
        debt.update();
        long after = balance(dsl, player, rules.id()) - paid;
        setBalance(dsl, player, rules.id(), after, now);
        ledger(dsl, txn, player, rules.id(), -paid, after, LedgerReason.SPEND, SourceType.DEBT, ref, null, null, now);
        return paid;
    }

    /** The player's open debts, by currency. */
    public List<Debt> debts(DSLContext dsl, PlayerId player) {
        return dsl.selectFrom(DEBT)
                .where(DEBT.PLAYER_ID.eq(player.value()), DEBT.OWED.gt(0L))
                .orderBy(DEBT.CURRENCY_ID)
                .fetch(row -> new Debt(new CurrencyId(row.getCurrencyId()), new Amount(row.getOwed()),
                        java.util.Arrays.stream(row.getCoveredBy()).map(LotKind::valueOf).collect(java.util.stream.Collectors.toSet()),
                        java.util.Arrays.stream(row.getBlocks()).map(DebtBlock::valueOf).collect(java.util.stream.Collectors.toSet()),
                        row.getSince().toInstant()));
    }

    /** @throws DomainException with {@link DomainError.InDebt} if an open debt blocks the action */
    public void requireNoDebt(PlayerTransaction tx, DebtBlock action) {
        for (Debt debt : debts(tx.dsl(), tx.playerId())) {
            if (debt.blocks().contains(action)) {
                throw new DomainException(new DomainError.InDebt(debt.currency(), debt.owed()));
            }
        }
    }

    private static long owed(DSLContext dsl, PlayerId player, CurrencyId currency) {
        Long owed = dsl.select(DEBT.OWED).from(DEBT)
                .where(DEBT.PLAYER_ID.eq(player.value()), DEBT.CURRENCY_ID.eq(currency.value()))
                .fetchOne(DEBT.OWED);
        return owed == null ? 0 : owed;
    }

    // ---------------------------------------------------------------- expiry and scope end

    /** Expires the player's lots whose expiry has passed: one ledger entry per currency. */
    public List<LedgerEntry> expire(PlayerTransaction tx) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        Instant now = clock.instant();
        Map<String, List<CurrencyLotRecord>> byCurrency = new LinkedHashMap<>();
        dsl.selectFrom(CURRENCY_LOT)
                .where(CURRENCY_LOT.PLAYER_ID.eq(player.value()),
                        CURRENCY_LOT.REMAINING.gt(0L),
                        CURRENCY_LOT.EXPIRES_AT.le(at(now)))
                .orderBy(CURRENCY_LOT.CURRENCY_ID, CURRENCY_LOT.LOT_ID)
                .fetch()
                .forEach(lot -> byCurrency.computeIfAbsent(lot.getCurrencyId(), key -> new ArrayList<>()).add(lot));
        if (byCurrency.isEmpty()) {
            return List.of();
        }
        TxnId txn = TxnId.next(clock, random);
        List<LedgerEntry> entries = new ArrayList<>();
        byCurrency.forEach((currency, lots) -> {
            CurrencyId id = new CurrencyId(currency);
            long total = drain(dsl, txn, lots);
            long after = balance(dsl, player, id) - total;
            setBalance(dsl, player, id, after, now);
            entries.add(ledger(dsl, txn, player, id, -total, after, LedgerReason.EXPIRY, SourceType.EXPIRY, EXPIRY_REF,
                    null, null, now));
        });
        Events.of(now, "currency_expired").player(tx).ref(txn)
                .with("currencies", entries.stream().map(e -> Events.map("currency", e.currency(), "amount", -e.delta())).toList()).record(dsl);
        return entries;
    }

    /**
     * Applies the end of a currency's scope to one player, as its {@code on_scope_end} says:
     * converts the balance, expires it, or keeps it. Lots past their expiry are expired first.
     * Idempotent: a second call finds no lots left to change. The scope must have been ended for
     * the player's region with {@link WalletJobs#endScope}.
     */
    public List<LedgerEntry> endScope(PlayerTransaction tx, CurrencyId currency) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        CurrencyRules rules = rules(dsl, currency);
        if (rules.global() || !scopeEnded(dsl, currency, player.region())) {
            throw new DomainException(new DomainError.Conflict("The scope of currency " + currency + " has not ended"));
        }
        List<LedgerEntry> entries = new ArrayList<>(expire(tx));
        if ("KEEP".equals(rules.scopeEndAction())) {
            return entries;
        }
        List<CurrencyLotRecord> lots = dsl.selectFrom(CURRENCY_LOT)
                .where(CURRENCY_LOT.PLAYER_ID.eq(player.value()),
                        CURRENCY_LOT.CURRENCY_ID.eq(currency.value()),
                        CURRENCY_LOT.REMAINING.gt(0L))
                .orderBy(CURRENCY_LOT.LOT_ID)
                .fetch();
        if (lots.isEmpty()) {
            return entries;
        }
        Instant now = clock.instant();
        TxnId txn = TxnId.next(clock, random);
        long total = drain(dsl, txn, lots);
        long after = balance(dsl, player, currency) - total;
        setBalance(dsl, player, currency, after, now);
        CurrencyRules.Conversion conversion = rules.scopeEnd();
        SourceRef ref = new SourceRef("scope-end:" + currency);
        SourceType type = conversion == null ? SourceType.EXPIRY : SourceType.SCOPE_CONVERSION;
        entries.add(ledger(dsl, txn, player, currency, -total, after, LedgerReason.SCOPE_END, type, ref, null, null, now));
        if (conversion != null) {
            long units = conversion.convert(total);
            if (units > 0) {
                CurrencyRules target = rules(dsl, conversion.to());
                credit(dsl, player, txn, now, target, Grant.free(target.id(), units, SourceType.SCOPE_CONVERSION, ref),
                        LedgerReason.CONVERSION, entries);
                payDebt(dsl, player, target, ref, now);
            }
        }
        return entries;
    }

    private static long drain(DSLContext dsl, TxnId txn, List<CurrencyLotRecord> lots) {
        long total = 0;
        for (CurrencyLotRecord lot : lots) {
            long remaining = lot.getRemaining();
            draw(dsl, txn, lot, remaining);
            total += remaining;
        }
        return total;
    }

    // ---------------------------------------------------------------- reads

    /**
     * The player's spendable balances, one per currency they ever held. Lots past their expiry
     * are not counted, even before the expiry job has run.
     *
     * @param soon the window for {@link BalanceView#expiringSoon()}
     */
    public List<BalanceView> balances(DSLContext dsl, PlayerId player, Duration soon) {
        Instant now = clock.instant();
        Instant horizon = now.plus(soon);
        record Sums(long paid, long free, long expiring, @Nullable Instant next) {}
        Map<String, Sums> sums = new TreeMap<>();
        dsl.select(BALANCE.CURRENCY_ID).from(BALANCE).where(BALANCE.PLAYER_ID.eq(player.value()))
                .forEach(row -> sums.put(row.value1(), new Sums(0, 0, 0, null)));
        dsl.selectFrom(CURRENCY_LOT)
                .where(CURRENCY_LOT.PLAYER_ID.eq(player.value()),
                        CURRENCY_LOT.REMAINING.gt(0L),
                        CURRENCY_LOT.EXPIRES_AT.isNull().or(CURRENCY_LOT.EXPIRES_AT.gt(at(now))))
                .forEach(lot -> {
                    Sums old = sums.getOrDefault(lot.getCurrencyId(), new Sums(0, 0, 0, null));
                    boolean paid = lot.getKind().equals(LotKind.PAID.name());
                    Instant expiry = lot.getExpiresAt() == null ? null : lot.getExpiresAt().toInstant();
                    boolean expiring = expiry != null && !expiry.isAfter(horizon);
                    Instant next = expiry == null ? old.next() : old.next() == null || expiry.isBefore(old.next()) ? expiry : old.next();
                    sums.put(lot.getCurrencyId(), new Sums(
                            old.paid() + (paid ? lot.getRemaining() : 0),
                            old.free() + (paid ? 0 : lot.getRemaining()),
                            old.expiring() + (expiring ? lot.getRemaining() : 0),
                            next));
                });
        Map<String, Amount> debts = new java.util.HashMap<>();
        debts(dsl, player).forEach(debt -> {
            debts.put(debt.currency().value(), debt.owed());
            sums.putIfAbsent(debt.currency().value(), new Sums(0, 0, 0, null));
        });
        List<BalanceView> views = new ArrayList<>();
        sums.forEach((currency, s) -> views.add(new BalanceView(new CurrencyId(currency), new Amount(s.paid() + s.free()),
                new Amount(s.paid()), new Amount(s.free()), new Amount(s.expiring()), s.next(),
                debts.getOrDefault(currency, Amount.ZERO))));
        return views;
    }

    /** How much of the currency the player can spend now: lots not yet expired. */
    public Amount spendable(DSLContext dsl, PlayerId player, CurrencyId currency) {
        return spendable(dsl, player, currency, Restriction.ANY);
    }

    /** As {@link #spendable(DSLContext, PlayerId, CurrencyId)}, counting only the lots the restriction allows. */
    public Amount spendable(DSLContext dsl, PlayerId player, CurrencyId currency, Restriction restriction) {
        java.math.BigDecimal sum = dsl.select(org.jooq.impl.DSL.sum(CURRENCY_LOT.REMAINING))
                .from(CURRENCY_LOT)
                .where(CURRENCY_LOT.PLAYER_ID.eq(player.value()),
                        CURRENCY_LOT.CURRENCY_ID.eq(currency.value()),
                        CURRENCY_LOT.KIND.in(java.util.Arrays.stream(LotKind.values()).filter(restriction::allows).map(LotKind::name).toList()),
                        CURRENCY_LOT.REMAINING.gt(0L),
                        CURRENCY_LOT.EXPIRES_AT.isNull().or(CURRENCY_LOT.EXPIRES_AT.gt(at(clock.instant()))))
                .fetchOne(0, java.math.BigDecimal.class);
        return sum == null ? Amount.ZERO : new Amount(sum.longValueExact());
    }

    /** The player's ledger, newest first. */
    public List<LedgerEntry> history(DSLContext dsl, PlayerId player, int limit) {
        return dsl.selectFrom(LEDGER)
                .where(LEDGER.PLAYER_ID.eq(player.value()))
                .orderBy(LEDGER.ENTRY_ID.desc())
                .limit(limit)
                .fetch(Wallet::entry);
    }

    // ---------------------------------------------------------------- shared

    static CurrencyRules rules(DSLContext dsl, CurrencyId currency) {
        CurrencyRecord row = dsl.selectFrom(CURRENCY).where(CURRENCY.CURRENCY_ID.eq(currency.value())).fetchOne();
        if (row == null) {
            throw new DomainException(new DomainError.NotFound("currency", currency.value()));
        }
        CurrencyRules.Conversion overflow = row.getOverflowTo() == null ? null
                : new CurrencyRules.Conversion(new CurrencyId(row.getOverflowTo()), row.getOverflowFrom(), row.getOverflowToUnits());
        CurrencyRules.Conversion scopeEnd = row.getScopeEndTo() == null ? null
                : new CurrencyRules.Conversion(new CurrencyId(row.getScopeEndTo()), row.getScopeEndFrom(), row.getScopeEndToUnits());
        return new CurrencyRules(currency, row.getKind(), row.getScopeType(), row.getCap(), overflow,
                "DISCARD".equals(row.getOverflowAction()), row.getScopeEndAction(), scopeEnd,
                List.of(row.getSpendOrder()), row.getDeprecatedAt() != null);
    }

    static boolean scopeEnded(DSLContext dsl, CurrencyId currency, RegionId region) {
        return dsl.fetchExists(CURRENCY_SCOPE_END,
                CURRENCY_SCOPE_END.CURRENCY_ID.eq(currency.value()),
                CURRENCY_SCOPE_END.REGION_ID.eq((short) region.value()));
    }

    private static long balance(DSLContext dsl, PlayerId player, CurrencyId currency) {
        Long amount = dsl.select(BALANCE.AMOUNT).from(BALANCE)
                .where(BALANCE.PLAYER_ID.eq(player.value()), BALANCE.CURRENCY_ID.eq(currency.value()))
                .fetchOne(BALANCE.AMOUNT);
        return amount == null ? 0 : amount;
    }

    static void setBalance(DSLContext dsl, PlayerId player, CurrencyId currency, long amount, Instant now) {
        dsl.insertInto(BALANCE)
                .set(BALANCE.PLAYER_ID, player.value())
                .set(BALANCE.REGION_ID, (short) player.region().value())
                .set(BALANCE.CURRENCY_ID, currency.value())
                .set(BALANCE.AMOUNT, amount)
                .set(BALANCE.UPDATED_AT, at(now))
                .onConflict(BALANCE.PLAYER_ID, BALANCE.CURRENCY_ID)
                .doUpdate()
                .set(BALANCE.AMOUNT, amount)
                .set(BALANCE.UPDATED_AT, at(now))
                .execute();
    }

    private static LedgerEntry ledger(DSLContext dsl, TxnId txn, PlayerId player, CurrencyId currency, long delta,
            long balanceAfter, LedgerReason reason, SourceType sourceType, SourceRef sourceRef,
            @Nullable Long overflowAmount, @Nullable OverflowAction overflowAction, Instant now) {
        LedgerRecord row = dsl.insertInto(LEDGER)
                .set(LEDGER.TXN_ID, txn.value())
                .set(LEDGER.PLAYER_ID, player.value())
                .set(LEDGER.REGION_ID, (short) player.region().value())
                .set(LEDGER.CURRENCY_ID, currency.value())
                .set(LEDGER.DELTA, delta)
                .set(LEDGER.BALANCE_AFTER, balanceAfter)
                .set(LEDGER.REASON, reason.name())
                .set(LEDGER.SOURCE_TYPE, sourceType.name())
                .set(LEDGER.SOURCE_REF, sourceRef.value())
                .set(LEDGER.OVERFLOW_AMOUNT, overflowAmount)
                .set(LEDGER.OVERFLOW_ACTION, overflowAction == null ? null : overflowAction.name())
                .set(LEDGER.CREATED_AT, at(now))
                .returning()
                .fetchSingle();
        return entry(row);
    }

    static LedgerEntry entry(LedgerRecord row) {
        return new LedgerEntry(row.getEntryId(), new TxnId(row.getTxnId()), new PlayerId(row.getPlayerId()),
                new CurrencyId(row.getCurrencyId()), row.getDelta(), row.getBalanceAfter(),
                LedgerReason.valueOf(row.getReason()), SourceType.valueOf(row.getSourceType()),
                new SourceRef(row.getSourceRef()), row.getOverflowAmount(),
                row.getOverflowAction() == null ? null : OverflowAction.valueOf(row.getOverflowAction()),
                row.getCreatedAt().toInstant());
    }

    static OffsetDateTime at(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
