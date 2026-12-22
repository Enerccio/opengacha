package org.opengacha.payments;

import static org.opengacha.persistence.jooq.Tables.CURRENCY_LOT;
import static org.opengacha.persistence.jooq.Tables.LEDGER;
import static org.opengacha.persistence.jooq.Tables.LOT_CONSUMPTION;
import static org.opengacha.persistence.jooq.Tables.PULL;
import static org.opengacha.persistence.jooq.Tables.REFUND_EVENT;
import static org.opengacha.persistence.jooq.Tables.REFUND_INCIDENT;
import static org.opengacha.persistence.jooq.Tables.REFUND_LOG;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.account.AccountAdministration;
import org.opengacha.audit.Events;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.value.Amount;
import org.opengacha.payments.store.StoreNotification;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.persistence.jooq.tables.records.RefundEventRecord;
import org.opengacha.persistence.jooq.tables.records.RefundIncidentRecord;
import org.opengacha.persistence.jooq.tables.records.StorePurchaseRecord;
import org.opengacha.wallet.Debt;
import org.opengacha.wallet.LedgerReason;
import org.opengacha.wallet.Platform;
import org.opengacha.wallet.RefundResult;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Wallet;

/**
 * Refunds and chargebacks (design §12). Notifications are stored first, then processed in the
 * background, each in a transaction of its own under the player's lock, exactly once. Both jobs
 * can run on every server at once.
 *
 * <p>Items are never taken back; {@link #trace} shows what a purchase paid for.
 */
public final class Refunds {

    /** How long a refund waits for a purchase nobody has sent a receipt for yet. */
    static final Duration UNMATCHED_FOR = Duration.ofDays(30);
    private static final Duration UNMATCHED_RETRY = Duration.ofHours(1);
    private static final Duration MAX_BACKOFF = Duration.ofHours(1);
    private static final Actor SYSTEM = new Actor("system:refunds");

    private final TransactionRunner runner;
    private final Clock clock;
    private final Wallet wallet;
    private final AccountAdministration accounts;
    private final RefundPolicy policy;

    public Refunds(TransactionRunner runner, Clock clock, Wallet wallet, AccountAdministration accounts, RefundPolicy policy) {
        this.runner = Objects.requireNonNull(runner, "runner");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.wallet = Objects.requireNonNull(wallet, "wallet");
        this.accounts = Objects.requireNonNull(accounts, "accounts");
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    // ---------------------------------------------------------------- intake

    /**
     * Stores verified notifications for {@link #processDue}. One the store sends again is ignored.
     *
     * @return how many were new
     */
    public int receive(DSLContext dsl, Platform platform, List<StoreNotification> notifications) {
        Instant now = clock.instant();
        int stored = 0;
        for (StoreNotification notification : notifications) {
            stored += dsl.insertInto(REFUND_EVENT)
                    .set(REFUND_EVENT.PLATFORM, platform.name())
                    .set(REFUND_EVENT.NOTIFICATION_ID, notification.notificationId())
                    .set(REFUND_EVENT.STORE_TRANSACTION_ID, notification.transactionId())
                    .set(REFUND_EVENT.KIND, notification.kind().name())
                    .set(REFUND_EVENT.OCCURRED_AT, Payments.at(notification.occurredAt()))
                    .set(REFUND_EVENT.RECEIVED_AT, Payments.at(now))
                    .set(REFUND_EVENT.NEXT_ATTEMPT_AT, Payments.at(now))
                    .onConflict(REFUND_EVENT.PLATFORM, REFUND_EVENT.NOTIFICATION_ID)
                    .doNothing()
                    .execute();
        }
        return stored;
    }

    // ---------------------------------------------------------------- processing

    /**
     * Processes up to {@code max} stored refunds that are due. One that fails is retried later and
     * does not hold up the others.
     *
     * @param onFailure told about each failure, with the event's ID
     * @return the number of events looked at; less than {@code max} means none are left
     */
    public int processDue(int max, BiConsumer<Long, RuntimeException> onFailure) {
        List<Long> due = runner.inTransaction(dsl -> dsl.select(REFUND_EVENT.EVENT_ID).from(REFUND_EVENT)
                .where(REFUND_EVENT.PROCESSED_AT.isNull(), REFUND_EVENT.NEXT_ATTEMPT_AT.le(Payments.at(clock.instant())))
                .orderBy(REFUND_EVENT.NEXT_ATTEMPT_AT, REFUND_EVENT.EVENT_ID)
                .limit(max)
                .fetch(REFUND_EVENT.EVENT_ID));
        for (Long id : due) {
            try {
                process(id);
            } catch (RuntimeException e) {
                postpone(id, e);
                onFailure.accept(id, e);
            }
        }
        return due.size();
    }

    private void process(long id) {
        StorePurchaseRecord purchase = runner.inTransaction(dsl -> {
            RefundEventRecord event = dsl.selectFrom(REFUND_EVENT).where(REFUND_EVENT.EVENT_ID.eq(id)).forUpdate().fetchSingle();
            if (event.getProcessedAt() != null) {
                return null;
            }
            StorePurchaseRecord found = Payments.find(dsl, Platform.valueOf(event.getPlatform()), event.getStoreTransactionId());
            if (found == null) {
                Instant now = clock.instant();
                if (event.getReceivedAt().toInstant().plus(UNMATCHED_FOR).isAfter(now)) {
                    event.setNextAttemptAt(Payments.at(now.plus(UNMATCHED_RETRY)));
                    event.update();
                } else {
                    finish(event, "UNMATCHED", null, null);
                }
            }
            return found;
        });
        if (purchase == null) {
            return;
        }
        runner.inPlayerTransaction(new PlayerId(purchase.getPlayerId()), tx -> {
            RefundEventRecord event = tx.dsl().selectFrom(REFUND_EVENT).where(REFUND_EVENT.EVENT_ID.eq(id)).forUpdate().fetchSingle();
            if (event.getProcessedAt() == null) { // else another server did it meanwhile
                reverse(tx, event, purchase);
            }
            return null;
        });
    }

    private void postpone(long id, RuntimeException failure) {
        runner.inTransaction(dsl -> {
            RefundEventRecord event = dsl.selectFrom(REFUND_EVENT).where(REFUND_EVENT.EVENT_ID.eq(id)).forUpdate().fetchSingle();
            if (event.getProcessedAt() == null) {
                int attempts = event.getAttempts() + 1;
                Duration wait = Duration.ofMinutes(1L << Math.min(attempts - 1, 6));
                String message = String.valueOf(failure.getMessage());
                event.setAttempts(attempts);
                event.setLastError(message.substring(0, Math.min(message.length(), 500)));
                event.setNextAttemptAt(Payments.at(clock.instant().plus(wait.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : wait)));
                event.update();
            }
            return null;
        });
    }

    private void reverse(PlayerTransaction tx, RefundEventRecord event, StorePurchaseRecord purchase) {
        DSLContext dsl = tx.dsl();
        UUID purchaseId = purchase.getPurchaseId();
        StoreNotification.Kind kind = StoreNotification.Kind.valueOf(event.getKind());
        log(tx, null, event.getEventId(), "REFUND_RECEIVED", null, null);
        if (kind == StoreNotification.Kind.PARTIAL_REFUND) {
            act(tx, RefundPolicy.Action.FLAG, "Purchase " + purchaseId + " was partly refunded: decide what to take back", null, event.getEventId());
            finish(event, "FLAGGED", purchaseId, null);
            return;
        }
        if (dsl.fetchExists(REFUND_EVENT, REFUND_EVENT.PURCHASE_ID.eq(purchaseId), REFUND_EVENT.OUTCOME.eq("REVERSED"))) {
            finish(event, "DUPLICATE", purchaseId, null);
            return;
        }

        boolean wasInDebt = !wallet.debts(dsl, tx.playerId()).isEmpty();
        SourceRef ref = new SourceRef("refund:" + event.getEventId());
        RefundResult result = wallet.refund(tx, List.of(Payments.paidRef(purchaseId), Payments.bonusRef(purchaseId)), ref);

        RefundIncidentRecord incident = joinable(dsl, tx.playerId(), purchase);
        boolean opened = incident == null;
        if (incident == null) {
            incident = open(tx, wasInDebt, wasInDebt || result.coveredDebt(), event.getEventId());
        }
        long incidentId = incident.getIncidentId();

        boolean anySpent = false;
        for (RefundResult.Line line : result.lines()) {
            if (line.removed() > 0) {
                log(tx, incidentId, event.getEventId(), "REMOVED", line.currency(), line.removed());
            }
            if (line.spent() > 0) {
                anySpent = true;
                if (policy.mode() == RefundPolicy.Mode.NEGATIVE_BALANCE) {
                    wallet.addDebt(tx, line.currency(), line.spent(), policy.debt(), ref);
                    log(tx, incidentId, event.getEventId(), "DEBT_CREATED", line.currency(), line.spent());
                }
            }
        }
        if (anySpent && policy.mode() == RefundPolicy.Mode.FLAG_ONLY) {
            act(tx, RefundPolicy.Action.FLAG, "Purchase " + purchaseId + " was refunded after its currency was spent",
                    incidentId, event.getEventId());
        }
        if (anySpent && policy.mode() == RefundPolicy.Mode.NEGATIVE_BALANCE) {
            incident.setMadeDebt(true);
            startGrace(tx, incident, event.getEventId());
        }
        if (opened && incident.getDuringDebt()) {
            log(tx, incidentId, event.getEventId(), "INCIDENT_DURING_DEBT", null, null);
            act(tx, policy.duringDebt(), "Another refund while in debt from an earlier one", incidentId, event.getEventId());
        }
        if (policy.repeatThreshold() > 0 && !incident.getCounted() && policy.repeatCounts().contains(kind)) {
            incident.setCounted(true);
            incident.update();
            int incidents = dsl.fetchCount(REFUND_INCIDENT, REFUND_INCIDENT.PLAYER_ID.eq(tx.playerId().value()),
                    REFUND_INCIDENT.COUNTED.isTrue(),
                    policy.repeatWindow() == null ? org.jooq.impl.DSL.noCondition()
                            : REFUND_INCIDENT.OPENED_AT.gt(Payments.at(clock.instant().minus(policy.repeatWindow()))));
            if (incidents >= policy.repeatThreshold()) {
                log(tx, incidentId, event.getEventId(), "REPEAT_THRESHOLD", null, null);
                act(tx, policy.repeatAction(), "Refund incident number " + incidents, incidentId, event.getEventId());
            }
        }
        incident.update();
        finish(event, "REVERSED", purchaseId, incidentId);
    }

    /**
     * The incident this refund belongs to: the latest one, if it is recent enough, unless the
     * purchase was made after that incident put the player in debt.
     */
    private @Nullable RefundIncidentRecord joinable(DSLContext dsl, PlayerId player, StorePurchaseRecord purchase) {
        RefundIncidentRecord latest = dsl.selectFrom(REFUND_INCIDENT)
                .where(REFUND_INCIDENT.PLAYER_ID.eq(player.value()))
                .orderBy(REFUND_INCIDENT.OPENED_AT.desc(), REFUND_INCIDENT.INCIDENT_ID.desc())
                .limit(1)
                .fetchOne();
        if (latest == null || !latest.getOpenedAt().toInstant().plus(policy.incidentWindow()).isAfter(clock.instant())
                || (latest.getMadeDebt() && purchase.getCreditedAt().isAfter(latest.getOpenedAt()))) {
            return null;
        }
        return latest;
    }

    private RefundIncidentRecord open(PlayerTransaction tx, boolean wasInDebt, boolean duringDebt, long eventId) {
        if (!wasInDebt) { // an earlier timer has nothing left to wait for, and must not run on for this incident
            for (RefundIncidentRecord old : running(tx)) {
                old.setGraceState("COVERED");
                old.update();
                log(tx, old.getIncidentId(), eventId, "GRACE_COVERED", null, null);
            }
        }
        return tx.dsl().insertInto(REFUND_INCIDENT)
                .set(REFUND_INCIDENT.PLAYER_ID, tx.playerId().value())
                .set(REFUND_INCIDENT.REGION_ID, (short) tx.playerId().region().value())
                .set(REFUND_INCIDENT.OPENED_AT, Payments.at(clock.instant()))
                .set(REFUND_INCIDENT.DURING_DEBT, duringDebt)
                .returning()
                .fetchSingle();
    }

    /** Starts the timer, unless one runs already: more refunds never give more time. */
    private void startGrace(PlayerTransaction tx, RefundIncidentRecord incident, long eventId) {
        if (policy.gracePeriod() == null || !incident.getGraceState().equals("NONE")
                || wallet.debts(tx.dsl(), tx.playerId()).isEmpty() || !running(tx).isEmpty()) {
            return;
        }
        incident.setGraceState("RUNNING");
        incident.setGraceEndsAt(Payments.at(clock.instant().plus(policy.gracePeriod())));
        log(tx, incident.getIncidentId(), eventId, "GRACE_STARTED", null, null);
    }

    private static List<RefundIncidentRecord> running(PlayerTransaction tx) {
        return tx.dsl().selectFrom(REFUND_INCIDENT)
                .where(REFUND_INCIDENT.PLAYER_ID.eq(tx.playerId().value()), REFUND_INCIDENT.GRACE_STATE.eq("RUNNING"))
                .fetch();
    }

    private void finish(RefundEventRecord event, String outcome, @Nullable UUID purchase, @Nullable Long incident) {
        event.setProcessedAt(Payments.at(clock.instant()));
        event.setNextAttemptAt(null);
        event.setOutcome(outcome);
        event.setPurchaseId(purchase);
        event.setIncidentId(incident);
        event.update();
    }

    private void act(PlayerTransaction tx, RefundPolicy.Action action, String reason, @Nullable Long incident, @Nullable Long event) {
        switch (action) {
            case FLAG -> {
                accounts.flag(tx, SYSTEM, reason);
                log(tx, incident, event, "FLAGGED", null, null);
            }
            case DISABLE_ACCOUNT -> {
                if (accounts.disable(tx, SYSTEM, reason)) {
                    log(tx, incident, event, "DISABLED", null, null);
                }
            }
        }
    }

    private void log(PlayerTransaction tx, @Nullable Long incident, @Nullable Long event, String kind,
            @Nullable CurrencyId currency, @Nullable Long amount) {
        tx.dsl().insertInto(REFUND_LOG)
                .set(REFUND_LOG.PLAYER_ID, tx.playerId().value())
                .set(REFUND_LOG.REGION_ID, (short) tx.playerId().region().value())
                .set(REFUND_LOG.INCIDENT_ID, incident)
                .set(REFUND_LOG.EVENT_ID, event)
                .set(REFUND_LOG.KIND, kind)
                .set(REFUND_LOG.CURRENCY_ID, currency == null ? null : currency.value())
                .set(REFUND_LOG.AMOUNT, amount)
                .set(REFUND_LOG.CREATED_AT, Payments.at(clock.instant()))
                .execute();
        Events.of(clock, "refund_" + kind.toLowerCase(java.util.Locale.ROOT)).player(tx).by(SYSTEM).with("incident_id", incident)
                .with("refund_event_id", event).with("currency", currency).with("amount", amount).record(tx.dsl());
    }

    // ---------------------------------------------------------------- grace periods

    /**
     * Ends grace periods that are over, and records the warning for those that soon will be.
     *
     * @return the number of timers looked at; less than {@code max} means none are left
     */
    public int runGrace(int max) {
        var now = Payments.at(clock.instant());
        var due = runner.inTransaction(dsl -> dsl.select(REFUND_INCIDENT.INCIDENT_ID, REFUND_INCIDENT.PLAYER_ID).from(REFUND_INCIDENT)
                .where(REFUND_INCIDENT.GRACE_STATE.eq("RUNNING"),
                        REFUND_INCIDENT.GRACE_ENDS_AT.le(now).or(REFUND_INCIDENT.GRACE_WARNED_AT.isNull()
                                .and(REFUND_INCIDENT.GRACE_ENDS_AT.le(now.plus(policy.graceWarning())))))
                .orderBy(REFUND_INCIDENT.GRACE_ENDS_AT)
                .limit(max)
                .fetch());
        for (var row : due) {
            runner.inPlayerTransaction(new PlayerId(row.value2()), tx -> {
                RefundIncidentRecord incident = tx.dsl().selectFrom(REFUND_INCIDENT)
                        .where(REFUND_INCIDENT.INCIDENT_ID.eq(row.value1())).fetchSingle();
                if (!incident.getGraceState().equals("RUNNING")) {
                    return null;
                }
                long id = incident.getIncidentId();
                if (wallet.debts(tx.dsl(), tx.playerId()).isEmpty()) {
                    incident.setGraceState("COVERED");
                    log(tx, id, null, "GRACE_COVERED", null, null);
                } else if (!incident.getGraceEndsAt().isAfter(now)) {
                    incident.setGraceState("EXPIRED");
                    log(tx, id, null, "GRACE_EXPIRED", null, null);
                    act(tx, policy.onGraceExpired(), "The debt from a refund was not covered in time", id, null);
                } else if (incident.getGraceWarnedAt() == null) {
                    incident.setGraceWarnedAt(now);
                    log(tx, id, null, "GRACE_WARNING", null, null);
                }
                incident.update();
                return null;
            });
        }
        return due.size();
    }

    // ---------------------------------------------------------------- reads

    /** What to tell the player: their open debts, and the deadline if there is one. */
    public DebtStatus status(DSLContext dsl, PlayerId player) {
        List<Debt> debts = wallet.debts(dsl, player);
        if (debts.isEmpty()) {
            return new DebtStatus(debts, null, false);
        }
        var ends = dsl.select(org.jooq.impl.DSL.min(REFUND_INCIDENT.GRACE_ENDS_AT)).from(REFUND_INCIDENT)
                .where(REFUND_INCIDENT.PLAYER_ID.eq(player.value()), REFUND_INCIDENT.GRACE_STATE.eq("RUNNING"))
                .fetchSingle().value1();
        return new DebtStatus(debts, ends == null ? null : ends.toInstant(),
                ends != null && !ends.toInstant().minus(policy.graceWarning()).isAfter(clock.instant()));
    }

    /** Everything a purchase's currency was used for, oldest first: pulls, shop purchases, expiry, the refund itself. */
    public List<LotUse> trace(DSLContext dsl, UUID purchase) {
        return dsl.select(LEDGER.CURRENCY_ID, LOT_CONSUMPTION.AMOUNT, LEDGER.REASON, LEDGER.SOURCE_TYPE, LEDGER.SOURCE_REF, LEDGER.CREATED_AT)
                .from(CURRENCY_LOT)
                .join(LOT_CONSUMPTION).on(LOT_CONSUMPTION.LOT_ID.eq(CURRENCY_LOT.LOT_ID))
                .join(LEDGER).on(LEDGER.TXN_ID.eq(LOT_CONSUMPTION.TXN_ID), LEDGER.CURRENCY_ID.eq(CURRENCY_LOT.CURRENCY_ID), LEDGER.DELTA.lt(0L))
                .where(CURRENCY_LOT.SOURCE_REF.in(Payments.paidRef(purchase).value(), Payments.bonusRef(purchase).value()))
                .orderBy(LEDGER.ENTRY_ID, CURRENCY_LOT.LOT_ID)
                .fetch(row -> new LotUse(new CurrencyId(row.value1()), new Amount(row.value2()).value(), LedgerReason.valueOf(row.value3()),
                        SourceType.valueOf(row.value4()), row.value5(), pulls(dsl, row.value4(), row.value5()), row.value6().toInstant()));
    }

    private static int pulls(DSLContext dsl, String type, String ref) {
        return type.equals(SourceType.PULL.name()) && ref.startsWith("batch:")
                ? dsl.fetchCount(PULL, PULL.BATCH_ID.eq(UUID.fromString(ref.substring("batch:".length()))))
                : 0;
    }
}
