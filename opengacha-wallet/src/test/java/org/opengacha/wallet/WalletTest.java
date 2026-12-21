package org.opengacha.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.opengacha.persistence.jooq.Tables.BALANCE;
import static org.opengacha.persistence.jooq.Tables.CURRENCY;
import static org.opengacha.persistence.jooq.Tables.CURRENCY_LOT;
import static org.opengacha.persistence.jooq.Tables.LEDGER;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.FundingSource;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.value.Amount;
import org.opengacha.common.value.Money;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.persistence.jooq.tables.records.CurrencyRecord;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.SeededRandom;
import org.opengacha.testing.TestData;

@PersistenceTest
class WalletTest {

    private static final CurrencyId PREMIUM = new CurrencyId("premium");
    private static final CurrencyId STAR = new CurrencyId("exchange_star");
    private static final CurrencyId SPARK = new CurrencyId("spark_limited");
    private static final CurrencyId TICKET = new CurrencyId("ticket");
    private static final Money UNIT = Money.of(2, "USD");

    private TransactionRunner runner;
    private MutableClock clock;
    private Wallet wallet;
    private Reconciliation reconciliation;
    private WalletJobs jobs;
    private RegionId region;
    private PlayerId player;
    private int refs;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        this.clock = clock;
        wallet = new Wallet(clock, new SeededRandom(7));
        reconciliation = new Reconciliation(clock);
        jobs = new WalletJobs(wallet, runner, clock);
        region = data.region();
        player = data.player(region);
        currency(STAR, "STANDARD", c -> {});
        currency(PREMIUM, "PREMIUM", c -> {});
        currency(TICKET, "TOKEN", c -> {
            c.setCap(5L);
            c.setOverflowAction("DISCARD");
        });
        currency(SPARK, "TOKEN", c -> {
            c.setScopeType("POOL");
            c.setScopeRef("limited_char");
            c.setCap(300L);
            c.setOverflowAction("CONVERT");
            c.setOverflowTo("exchange_star");
            c.setOverflowFrom(1);
            c.setOverflowToUnits(10);
            c.setScopeEndAction("CONVERT");
            c.setScopeEndTo("exchange_star");
            c.setScopeEndFrom(1);
            c.setScopeEndToUnits(10);
        });
    }

    private void currency(CurrencyId id, String kind, Consumer<CurrencyRecord> customize) {
        runner.inTransaction(dsl -> {
            CurrencyRecord row = dsl.newRecord(CURRENCY);
            row.setCurrencyId(id.value());
            row.setKind(kind);
            row.setScopeType("GLOBAL");
            row.setSpendOrder(new String[] {"FREE_EXPIRING", "FREE", "PAID"});
            row.setCreatedAt(OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
            row.setUpdatedAt(row.getCreatedAt());
            customize.accept(row);
            return row.insert();
        });
    }

    private SourceRef ref() {
        return new SourceRef("ref-" + ++refs);
    }

    private GrantResult grant(Grant grant) {
        return grant(player, grant);
    }

    private GrantResult grant(PlayerId who, Grant grant) {
        return runner.inPlayerTransaction(who, tx -> wallet.grant(tx, grant));
    }

    private GrantResult free(CurrencyId currency, long amount) {
        return grant(Grant.free(currency, amount, SourceType.EVENT, ref()));
    }

    private SpendResult spend(CurrencyId currency, long amount) {
        return spend(Spend.of(currency, amount, SourceType.PULL, ref()));
    }

    private SpendResult spend(Spend spend) {
        return runner.inPlayerTransaction(player, tx -> wallet.spend(tx, spend));
    }

    private long balance(CurrencyId currency) {
        return balances().stream().filter(b -> b.currency().equals(currency)).mapToLong(b -> b.amount().value()).sum();
    }

    private List<BalanceView> balances() {
        return runner.inTransaction(dsl -> wallet.balances(dsl, player, Duration.ofDays(3)));
    }

    private List<Reconciliation.Mismatch> mismatches() {
        return runner.inTransaction(dsl -> reconciliation.check(dsl));
    }

    private int rebuild() {
        return runner.inPlayerTransaction(player, reconciliation::rebuildBalances);
    }

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    @Test
    void grantWritesLotLedgerAndBalance() {
        GrantResult result = grant(Grant.paid(PREMIUM, 60, new SourceRef("apple-tx-1"), Platform.APPLE, UNIT));

        assertThat(result.replayed()).isFalse();
        assertThat(result.granted()).isEqualTo(new Amount(60));
        LedgerEntry entry = result.entries().getFirst();
        assertThat(entry.delta()).isEqualTo(60);
        assertThat(entry.balanceAfter()).isEqualTo(60);
        assertThat(entry.reason()).isEqualTo(LedgerReason.GRANT);
        assertThat(entry.sourceType()).isEqualTo(SourceType.IAP);
        free(PREMIUM, 40);
        assertThat(balances()).containsExactly(new BalanceView(PREMIUM, new Amount(100), new Amount(60), new Amount(40), Amount.ZERO, null, Amount.ZERO));
        assertThat(mismatches()).isEmpty();
    }

    @Test
    void grantsAreIdempotentPerSource() {
        Grant grant = Grant.free(STAR, 10, SourceType.PULL_REWARD, new SourceRef("pull-1"));

        GrantResult first = grant(grant);
        GrantResult second = grant(grant);

        assertThat(second.replayed()).isTrue();
        assertThat(second.txn()).isEqualTo(first.txn());
        assertThat(second.entries()).isEqualTo(first.entries());
        assertThat(balance(STAR)).isEqualTo(10);
        // the same reference from another source type is another grant
        grant(Grant.free(STAR, 5, SourceType.ACQUISITION, new SourceRef("pull-1")));
        assertThat(balance(STAR)).isEqualTo(15);
    }

    @Test
    void invalidGrants() {
        assertThatIllegalArgumentException().isThrownBy(() -> Grant.free(STAR, 0, SourceType.EVENT, ref()));
        assertThatIllegalArgumentException().isThrownBy(() -> Grant.paid(PREMIUM, 5, ref(), Platform.NONE, UNIT));
        assertThat(error(() -> grant(Grant.paid(STAR, 5, ref(), Platform.WEB, UNIT))))
                .isEqualTo(new DomainError.Validation("kind", "Only a premium currency can be paid; exchange_star is standard"));
        assertThat(error(() -> free(new CurrencyId("nothing"), 1))).isEqualTo(new DomainError.NotFound("currency", "nothing"));
    }

    @Test
    void spendsFollowTheSpendOrder() {
        Instant now = clock.instant();
        grant(Grant.paid(PREMIUM, 30, ref(), Platform.GOOGLE, UNIT));
        free(PREMIUM, 20);
        grant(Grant.free(PREMIUM, 10, SourceType.LOGIN, ref()).expiringAt(now.plus(Duration.ofDays(10))));
        grant(Grant.free(PREMIUM, 5, SourceType.LOGIN, ref()).expiringAt(now.plus(Duration.ofDays(2))));

        SpendResult result = spend(PREMIUM, 50);

        assertThat(result.draws()).extracting(Draw::amount, Draw::kind).containsExactly(
                org.assertj.core.groups.Tuple.tuple(new Amount(5), LotKind.FREE),   // expiring soonest
                org.assertj.core.groups.Tuple.tuple(new Amount(10), LotKind.FREE),  // expiring later
                org.assertj.core.groups.Tuple.tuple(new Amount(20), LotKind.FREE),  // free, no expiry
                org.assertj.core.groups.Tuple.tuple(new Amount(15), LotKind.PAID)); // paid last
        assertThat(result.free()).isEqualTo(new Amount(35));
        assertThat(result.paid()).isEqualTo(new Amount(15));
        assertThat(result.funding()).containsExactly(
                new FundingShare(new FundingSource("premium_free"), new Amount(35)),
                new FundingShare(new FundingSource("premium_paid"), new Amount(15)));
        // a ten-pull at 5 each: pulls 1-7 are free, 8-10 paid
        List<List<FundingShare>> perPull = result.split(java.util.Collections.nCopies(10, new Amount(5)));
        assertThat(perPull.get(6)).containsExactly(new FundingShare(new FundingSource("premium_free"), new Amount(5)));
        assertThat(perPull.get(7)).containsExactly(new FundingShare(new FundingSource("premium_paid"), new Amount(5)));
        assertThat(result.entry().delta()).isEqualTo(-50);
        assertThat(result.entry().balanceAfter()).isEqualTo(15);
        assertThat(balance(PREMIUM)).isEqualTo(15);
        assertThat(mismatches()).isEmpty();
    }

    @Test
    void aMultiPullCanStraddleFundingSources() {
        free(PREMIUM, 7);
        grant(Grant.paid(PREMIUM, 10, ref(), Platform.WEB, UNIT));

        SpendResult result = spend(PREMIUM, 15);

        assertThat(result.split(List.of(new Amount(5), new Amount(5), new Amount(5)))).containsExactly(
                List.of(new FundingShare(new FundingSource("premium_free"), new Amount(5))),
                List.of(new FundingShare(new FundingSource("premium_free"), new Amount(2)),
                        new FundingShare(new FundingSource("premium_paid"), new Amount(3))),
                List.of(new FundingShare(new FundingSource("premium_paid"), new Amount(5))));
    }

    @Test
    void insufficientFundsChangesNothing() {
        free(PREMIUM, 10);
        grant(Grant.paid(PREMIUM, 10, ref(), Platform.WEB, UNIT));
        grant(Grant.free(PREMIUM, 50, SourceType.LOGIN, ref()).expiringAt(clock.instant().plusSeconds(60)));
        clock.advance(Duration.ofMinutes(2)); // the 50 expired, though no job has run yet

        assertThat(error(() -> spend(PREMIUM, 21)))
                .isEqualTo(new DomainError.InsufficientFunds(PREMIUM, new Amount(21), new Amount(20)));
        assertThat(error(() -> spend(Spend.of(PREMIUM, 11, SourceType.SHOP, ref()).only(Restriction.PAID_ONLY))))
                .isEqualTo(new DomainError.InsufficientFunds(PREMIUM, new Amount(11), new Amount(10)));
        assertThat(balance(PREMIUM)).isEqualTo(20);

        SpendResult paidOnly = spend(Spend.of(PREMIUM, 10, SourceType.SHOP, ref()).only(Restriction.PAID_ONLY));
        assertThat(paidOnly.paid()).isEqualTo(new Amount(10));
        assertThat(mismatches()).isEmpty();
    }

    @Test
    void overflowIsConvertedOrDiscardedAndRecorded() {
        free(SPARK, 250);

        GrantResult result = free(SPARK, 100);

        assertThat(result.granted()).isEqualTo(new Amount(50));
        assertThat(result.overflow()).isEqualTo(new Amount(50));
        assertThat(result.entries().getFirst().overflowAction()).isEqualTo(OverflowAction.CONVERT);
        assertThat(result.conversions()).singleElement().satisfies(entry -> {
            assertThat(entry.currency()).isEqualTo(STAR);
            assertThat(entry.delta()).isEqualTo(500);
            assertThat(entry.reason()).isEqualTo(LedgerReason.CONVERSION);
            assertThat(entry.sourceType()).isEqualTo(SourceType.OVERFLOW_CONVERSION);
            assertThat(entry.txn()).isEqualTo(result.txn());
        });
        assertThat(balance(SPARK)).isEqualTo(300);
        assertThat(balance(STAR)).isEqualTo(500);

        free(TICKET, 4);
        GrantResult discarded = free(TICKET, 3);
        assertThat(discarded.granted()).isEqualTo(new Amount(1));
        assertThat(discarded.overflow()).isEqualTo(new Amount(2));
        assertThat(discarded.entries().getFirst().overflowAction()).isEqualTo(OverflowAction.DISCARD);
        assertThat(discarded.conversions()).isEmpty();
        // at the cap, a grant still leaves a ledger entry: nothing is lost silently
        GrantResult full = free(TICKET, 1);
        assertThat(full.granted()).isEqualTo(Amount.ZERO);
        assertThat(full.entries().getFirst().overflowAmount()).isEqualTo(1);
        assertThat(balance(TICKET)).isEqualTo(5);
        assertThat(mismatches()).isEmpty();
    }

    @Test
    void expiredLotsAreExpiredByTheJob() {
        grant(Grant.free(STAR, 30, SourceType.LOGIN, ref()).expiringAt(clock.instant().plus(Duration.ofDays(2))));
        free(STAR, 5);
        assertThat(balances()).singleElement().satisfies(view -> {
            assertThat(view.expiringSoon()).isEqualTo(new Amount(30));
            assertThat(view.nextExpiry()).isEqualTo(clock.instant().plus(Duration.ofDays(2)));
        });
        assertThat(jobs.expireDue(100)).isZero();

        clock.advance(Duration.ofDays(2));
        assertThat(jobs.expireDue(100)).isEqualTo(1);
        assertThat(jobs.expireDue(100)).isZero();

        List<LedgerEntry> history = runner.inTransaction(dsl -> wallet.history(dsl, player, 10));
        assertThat(history.getFirst().reason()).isEqualTo(LedgerReason.EXPIRY);
        assertThat(history.getFirst().delta()).isEqualTo(-30);
        assertThat(history.getFirst().balanceAfter()).isEqualTo(5);
        assertThat(balance(STAR)).isEqualTo(5);
        assertThat(mismatches()).isEmpty();
    }

    @Test
    void scopeEndConvertsTheBalanceAndStopsGrants() {
        free(SPARK, 42);

        WalletJobs.ScopeEndReport report = jobs.endScope(SPARK, region, new Actor("ops"), "banner family retired");

        assertThat(report).isEqualTo(new WalletJobs.ScopeEndReport(SPARK, region, 1, false));
        assertThat(balance(SPARK)).isZero();
        assertThat(balance(STAR)).isEqualTo(420);
        assertThat(error(() -> free(SPARK, 1)))
                .isEqualTo(new DomainError.Conflict("The scope of currency spark_limited has ended"));
        assertThat(jobs.endScope(SPARK, region, new Actor("ops"), "again"))
                .isEqualTo(new WalletJobs.ScopeEndReport(SPARK, region, 0, true));
        assertThat(error(() -> jobs.endScope(STAR, region, new Actor("ops"), "no")))
                .isEqualTo(new DomainError.Validation("currency", "exchange_star is global: its scope never ends"));
        assertThat(mismatches()).isEmpty();
    }

    @Test
    void internalAccountsGetInternalLots(TestData data) {
        PlayerId tester = data.player(region, "TESTER");

        grant(tester, Grant.free(STAR, 10, SourceType.ADMIN_GRANT, ref()));
        free(STAR, 10);

        List<String> classes = runner.inTransaction(dsl -> dsl.select(CURRENCY_LOT.GRANT_CLASS)
                .from(CURRENCY_LOT).orderBy(CURRENCY_LOT.LOT_ID).fetch(CURRENCY_LOT.GRANT_CLASS));
        assertThat(classes).containsExactly("INTERNAL", "PLAYER");
    }

    @Test
    void theLedgerIsAppendOnlyAndLotsOnlyDrain() {
        free(STAR, 10);

        assertThatExceptionOfType(DataAccessException.class).isThrownBy(() -> runner.inTransaction(dsl ->
                dsl.update(LEDGER).set(LEDGER.DELTA, 1000L).execute()));
        assertThatExceptionOfType(DataAccessException.class).isThrownBy(() -> runner.inTransaction(dsl ->
                dsl.update(CURRENCY_LOT).set(CURRENCY_LOT.REMAINING, 11L).execute()))
                .withMessageContaining("remaining");
        assertThatExceptionOfType(DataAccessException.class).isThrownBy(() -> runner.inTransaction(dsl ->
                dsl.update(CURRENCY_LOT).set(CURRENCY_LOT.ORIGINAL, 9L).set(CURRENCY_LOT.REMAINING, 9L).execute()))
                .withMessageContaining("only remaining can change");
        assertThatExceptionOfType(DataAccessException.class).isThrownBy(() -> runner.inTransaction(dsl ->
                dsl.update(BALANCE).set(BALANCE.AMOUNT, -1L).execute()));
    }

    @Test
    void reconciliationFindsAndRebuildsADriftedBalance() {
        free(STAR, 10);
        spend(STAR, 4);
        runner.inTransaction(dsl -> dsl.update(BALANCE).set(BALANCE.AMOUNT, 99L).execute());

        assertThat(mismatches()).containsExactly(new Reconciliation.Mismatch(player, STAR, 6, 99, 6));
        List<Reconciliation.Mismatch> mine = runner.inTransaction(dsl -> reconciliation.check(dsl, player));
        assertThat(mine).hasSize(1);

        assertThat(rebuild()).isEqualTo(1);
        assertThat(mismatches()).isEmpty();
        assertThat(rebuild()).isZero();
    }

    @Test
    void parallelSpendsNeverOverdraw() throws Exception {
        free(STAR, 100);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 30; i++) {
                SourceRef ref = ref();
                futures.add(pool.submit(() -> {
                    try {
                        spend(Spend.of(STAR, 7, SourceType.SHOP, ref));
                        succeeded.incrementAndGet();
                    } catch (DomainException e) {
                        assertThat(e.error()).isInstanceOf(DomainError.InsufficientFunds.class);
                        refused.incrementAndGet();
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertThat(succeeded.get()).isEqualTo(14); // 14 x 7 = 98
        assertThat(refused.get()).isEqualTo(16);
        assertThat(balance(STAR)).isEqualTo(2);
        assertThat(mismatches()).isEmpty();
    }

    /** A lot as the test's model of the wallet sees it; {@code seq} follows lot ID order. */
    private static final class ModelLot {
        final int seq;
        final LotKind kind;
        final Instant expiry;
        long remaining;

        ModelLot(int seq, LotKind kind, Instant expiry, long remaining) {
            this.seq = seq;
            this.kind = kind;
            this.expiry = expiry;
            this.remaining = remaining;
        }

        int group() {
            return kind == LotKind.PAID ? 2 : expiry == null ? 1 : 0;
        }
    }

    /**
     * Random grants, spends and expiries against an independent model of the lots: every spend
     * draws exactly what the model predicts from the spend order, balances match, and the
     * invariant holds after every step.
     */
    @Test
    void randomOperationsMatchAModel() {
        SeededRandom random = new SeededRandom(2027);
        List<ModelLot> model = new ArrayList<>();
        java.util.Comparator<ModelLot> order = java.util.Comparator.comparingInt(ModelLot::group)
                .thenComparing(lot -> lot.expiry, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                .thenComparingInt(lot -> lot.seq);
        for (int step = 0; step < 200; step++) {
            Instant now = clock.instant();
            int op = random.nextInt(10);
            if (op < 4) {
                long amount = 1 + random.nextInt(50);
                boolean paid = random.nextInt(2) == 0;
                Grant grant = paid
                        ? Grant.paid(PREMIUM, amount, ref(), Platform.WEB, UNIT)
                        : Grant.free(PREMIUM, amount, SourceType.EVENT, ref());
                Instant expiry = random.nextInt(3) == 0 ? now.plus(Duration.ofHours(1 + random.nextInt(48))) : null;
                if (expiry != null) {
                    grant = grant.expiringAt(expiry);
                }
                grant(grant);
                model.add(new ModelLot(model.size(), grant.kind(), expiry, amount));
            } else if (op < 8) {
                long amount = 1 + random.nextInt(60);
                List<ModelLot> usable = model.stream()
                        .filter(lot -> lot.remaining > 0 && (lot.expiry == null || lot.expiry.isAfter(now)))
                        .sorted(order)
                        .toList();
                long available = usable.stream().mapToLong(lot -> lot.remaining).sum();
                if (available < amount) {
                    assertThat(error(() -> spend(PREMIUM, amount))).as("step %d", step)
                            .isEqualTo(new DomainError.InsufficientFunds(PREMIUM, new Amount(amount), new Amount(available)));
                } else {
                    List<Long> expected = new ArrayList<>();
                    long need = amount;
                    for (ModelLot lot : usable) {
                        if (need == 0) {
                            break;
                        }
                        long take = Math.min(need, lot.remaining);
                        lot.remaining -= take;
                        need -= take;
                        expected.add(take);
                    }
                    SpendResult result = spend(PREMIUM, amount);
                    assertThat(result.draws()).as("step %d", step)
                            .extracting(draw -> draw.amount().value()).containsExactlyElementsOf(expected);
                }
            } else {
                clock.advance(Duration.ofHours(random.nextInt(12)));
                jobs.expireDue(10);
                Instant later = clock.instant();
                model.stream().filter(lot -> lot.expiry != null && !lot.expiry.isAfter(later)).forEach(lot -> lot.remaining = 0);
            }
            long expectedBalance = model.stream().mapToLong(lot -> lot.remaining).sum();
            assertThat(balance(PREMIUM)).as("step %d", step).isEqualTo(expectedBalance);
            assertThat(mismatches()).as("step %d", step).isEmpty();
        }
    }
}
