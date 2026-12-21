package org.opengacha.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.opengacha.persistence.jooq.Tables.PLAYER;
import static org.opengacha.persistence.jooq.Tables.REFUND_EVENT;
import static org.opengacha.persistence.jooq.Tables.REFUND_LOG;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.account.AccountAdministration;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.value.Money;
import org.opengacha.payments.store.StoreNotification;
import org.opengacha.payments.store.VerifiedPurchase;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.SeededRandom;
import org.opengacha.testing.TestData;
import org.opengacha.wallet.BalanceView;
import org.opengacha.wallet.DebtBlock;
import org.opengacha.wallet.DebtTerms;
import org.opengacha.wallet.Grant;
import org.opengacha.wallet.LotKind;
import org.opengacha.wallet.Platform;
import org.opengacha.wallet.Reconciliation;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Spend;
import org.opengacha.wallet.Wallet;

/** Crediting purchases and taking them back. gems_100 grants 100 paid; gems_bonus 300 paid, 30 free and 5 tickets. */
@PersistenceTest
class RefundsTest {

    private static final CurrencyId GEM = new CurrencyId("gem");
    private static final CurrencyId TICKET = new CurrencyId("ticket");
    private static final Instant START = Instant.parse("2027-01-01T00:00:00Z");

    private TransactionRunner runner;
    private MutableClock clock;
    private Wallet wallet;
    private Payments payments;
    private AccountAdministration accounts;
    private TestData data;
    private PlayerId player;
    private int next;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        SeededRandom random = new SeededRandom(1);
        this.runner = runner;
        this.clock = clock;
        this.data = data;
        clock.set(START);
        wallet = new Wallet(clock, random);
        payments = new Payments(clock, random, wallet);
        accounts = new AccountAdministration(clock);
        data.currency("gem", "PREMIUM");
        data.currency("ticket", "TOKEN");
        data.storeProducts(1);
        data.storeProduct(1, "gems_100", "gem", 100, Map.of());
        data.storeProduct(1, "gems_bonus", "gem", 300, Map.of("gem", 30L, "ticket", 5L));
        player = data.player();
    }

    /** Whatever happened, lots, balance and ledger agree. */
    @AfterEach
    void reconcile() {
        List<Reconciliation.Mismatch> mismatches = runner.inTransaction(dsl -> new Reconciliation(clock).check(dsl));
        assertThat(mismatches).isEmpty();
    }

    // ---------------------------------------------------------------- helpers

    private static RefundPolicy policy(Function<Builder, Builder> change) {
        return change.apply(new Builder()).build();
    }

    private static final class Builder {
        RefundPolicy.Mode mode = RefundPolicy.Mode.NEGATIVE_BALANCE;
        Set<LotKind> coveredBy = Set.of(LotKind.PAID, LotKind.FREE);
        Duration grace;
        int threshold;
        Duration repeatWindow;
        Set<StoreNotification.Kind> counts = Set.of(StoreNotification.Kind.REFUND, StoreNotification.Kind.CHARGEBACK);
        RefundPolicy.Action repeat = RefundPolicy.Action.FLAG;
        RefundPolicy.Action duringDebt = RefundPolicy.Action.FLAG;

        RefundPolicy build() {
            return new RefundPolicy(mode, new DebtTerms(coveredBy, Set.of(DebtBlock.PULL)), grace, Duration.ofDays(3),
                    RefundPolicy.Action.DISABLE_ACCOUNT, Duration.ofHours(72), threshold, repeatWindow, counts, repeat, duringDebt);
        }
    }

    private Refunds refunds(Function<Builder, Builder> change) {
        return new Refunds(runner, clock, wallet, accounts, policy(change));
    }

    private Refunds refunds() {
        return refunds(b -> b);
    }

    private static VerifiedPurchase purchase(String transaction, String product) {
        return new VerifiedPurchase(transaction, product, 1, START, Money.of(99, "EUR"), null, false);
    }

    private CreditOutcome buy(String transaction, String product) {
        return runner.inPlayerTransaction(player, tx -> payments.credit(tx, Platform.APPLE, purchase(transaction, product)));
    }

    private void spend(CurrencyId currency, long amount) {
        runner.inPlayerTransaction(player, tx -> wallet.spend(tx, Spend.of(currency, amount, SourceType.PULL, new SourceRef("p" + next++))));
    }

    private void earn(long amount) {
        runner.inPlayerTransaction(player, tx -> wallet.grant(tx, Grant.free(GEM, amount, SourceType.EVENT, new SourceRef("e" + next++))));
    }

    private void refund(Refunds refunds, String transaction, StoreNotification.Kind kind) {
        runner.inTransaction(dsl -> refunds.receive(dsl, Platform.APPLE,
                List.of(new StoreNotification(kind, "n" + next++, transaction, clock.instant()))));
        process(refunds);
    }

    private void refund(Refunds refunds, String transaction) {
        refund(refunds, transaction, StoreNotification.Kind.REFUND);
    }

    private static void process(Refunds refunds) {
        refunds.processDue(100, (event, failure) -> {
            throw failure;
        });
    }

    private long[] gems() {
        BalanceView view = runner.inTransaction(dsl -> wallet.balances(dsl, player, Duration.ZERO)).stream()
                .filter(b -> b.currency().equals(GEM)).findFirst().orElseThrow();
        return new long[] {view.paid().value(), view.free().value(), view.debt().value()};
    }

    private List<String> log() {
        return runner.inTransaction(dsl -> dsl.select(REFUND_LOG.KIND).from(REFUND_LOG).orderBy(REFUND_LOG.LOG_ID).fetch(REFUND_LOG.KIND));
    }

    private List<String> outcomes() {
        return runner.inTransaction(dsl -> dsl.select(REFUND_EVENT.OUTCOME).from(REFUND_EVENT).orderBy(REFUND_EVENT.EVENT_ID)
                .fetch(REFUND_EVENT.OUTCOME));
    }

    private List<PurchaseSummary> history() {
        return runner.inTransaction(dsl -> payments.history(dsl, player, 10));
    }

    private List<LotUse> trace(CreditOutcome purchase) {
        return runner.inTransaction(dsl -> refunds().trace(dsl, purchase.purchaseId()));
    }

    private boolean disabled() {
        return runner.inTransaction(dsl -> dsl.fetchExists(PLAYER, PLAYER.PLAYER_ID.eq(player.value()), PLAYER.DISABLED_AT.isNotNull()));
    }

    private boolean flagged() {
        return runner.inTransaction(dsl -> dsl.fetchExists(PLAYER, PLAYER.PLAYER_ID.eq(player.value()), PLAYER.FLAGGED_AT.isNotNull()));
    }

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    // ---------------------------------------------------------------- crediting

    @Test
    void aPurchaseIsCreditedOnce() {
        CreditOutcome first = buy("t1", "gems_bonus");
        CreditOutcome again = buy("t1", "gems_bonus");

        assertThat(first.replayed()).isFalse();
        assertThat(first.lines()).containsExactly(new CreditOutcome.Line(GEM, true, 300, 0),
                new CreditOutcome.Line(GEM, false, 30, 0), new CreditOutcome.Line(TICKET, false, 5, 0));
        assertThat(again.replayed()).isTrue();
        assertThat(again.purchaseId()).isEqualTo(first.purchaseId());
        assertThat(gems()).containsExactly(300, 30, 0);

        PlayerId other = data.player();
        assertThat(error(() -> runner.inPlayerTransaction(other, tx -> payments.credit(tx, Platform.APPLE, purchase("t1", "gems_bonus")))))
                .isInstanceOf(DomainError.Forbidden.class);
        assertThat(history()).singleElement().satisfies(summary -> {
            assertThat(summary.price()).isEqualTo(Money.of(99, "EUR"));
            assertThat(summary.refundedAt()).isNull();
        });
    }

    @Test
    void concurrentReceiptsCreditOnce() throws Exception {
        PlayerId other = data.player();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                PlayerId who = i % 2 == 0 ? player : other;
                results.add(pool.submit(() -> {
                    try {
                        return !runner.inPlayerTransaction(who, tx -> payments.credit(tx, Platform.APPLE, purchase("t1", "gems_100"))).replayed();
                    } catch (DomainException e) {
                        return false;
                    }
                }));
            }
            int credited = 0;
            for (Future<Boolean> result : results) {
                credited += result.get() ? 1 : 0;
            }
            assertThat(credited).isEqualTo(1);
        }
    }

    @Test
    void foreignUnknownAndQuantityPurchases() {
        PlayerId other = data.player();
        VerifiedPurchase foreign = new VerifiedPurchase("t1", "gems_100", 1, START, null, other, false);
        assertThat(error(() -> runner.inPlayerTransaction(player, tx -> payments.credit(tx, Platform.APPLE, foreign))))
                .isInstanceOf(DomainError.Forbidden.class);
        assertThat(error(() -> buy("t2", "gems_999")).message()).contains("Unknown product gems_999");

        VerifiedPurchase three = new VerifiedPurchase("t3", "gems_100", 3, START, null, player, false);
        runner.inPlayerTransaction(player, tx -> payments.credit(tx, Platform.GOOGLE, three));
        assertThat(gems()).containsExactly(300, 0, 0);
    }

    @Test
    void theNewestListWithTheProductDecides() {
        data.storeProducts(2);
        data.storeProduct(2, "gems_100", "gem", 120, Map.of());

        buy("t1", "gems_100");
        assertThat(gems()).as("v2").containsExactly(120, 0, 0);
        buy("t2", "gems_bonus");
        assertThat(gems()).as("only in v1, still honoured").containsExactly(420, 30, 0);
    }

    // ---------------------------------------------------------------- refunds

    @Test
    void anUnspentPurchaseIsTakenBackWhole() {
        CreditOutcome bought = buy("t1", "gems_bonus");
        earn(10);

        refund(refunds(), "t1");

        assertThat(gems()).containsExactly(0, 10, 0);
        assertThat(log()).containsExactly("REFUND_RECEIVED", "REMOVED", "REMOVED");
        assertThat(outcomes()).containsExactly("REVERSED");
        assertThat(history().getFirst().refundedAt()).isEqualTo(START);
        assertThat(trace(bought)).allSatisfy(use ->
                assertThat(use.sourceType()).isEqualTo(SourceType.REFUND_REVERSAL));
        assertThat(error(() -> refundThenBuyAgain("t2")).message()).as("a refund that came first").contains("refunded");
    }

    private void refundThenBuyAgain(String transaction) {
        refund(refunds(), transaction);
        buy(transaction, "gems_100");
    }

    @Test
    void whatWasSpentBecomesADebtThatNewCurrencyPays() {
        CreditOutcome bought = buy("t1", "gems_100");
        spend(GEM, 70);

        refund(refunds(), "t1");

        assertThat(gems()).containsExactly(0, 0, 70);
        assertThat(error(() -> runner.inPlayerTransaction(player, tx -> {
            wallet.requireNoDebt(tx, DebtBlock.PULL);
            return null;
        }))).isEqualTo(new DomainError.InDebt(GEM, new org.opengacha.common.value.Amount(70)));
        assertThat(trace(bought)).extracting(LotUse::sourceType, LotUse::amount)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(SourceType.PULL, 70L),
                        org.assertj.core.groups.Tuple.tuple(SourceType.REFUND_REVERSAL, 30L));

        earn(20);
        assertThat(gems()).as("free currency covers it too").containsExactly(0, 0, 50);
        CreditOutcome cover = buy("t2", "gems_100");
        assertThat(cover.lines().getFirst().debtPaid()).isEqualTo(50);
        assertThat(gems()).containsExactly(50, 0, 0);
        runner.inPlayerTransaction(player, tx -> {
            wallet.requireNoDebt(tx, DebtBlock.PULL);
            return null;
        });
    }

    @Test
    void currencyStillHeldPaysAtOnceAsThePolicyAllows() {
        buy("t1", "gems_100");
        spend(GEM, 100);
        buy("t2", "gems_100");
        earn(40);

        refund(refunds(b -> {
            b.coveredBy = Set.of(LotKind.PAID);
            return b;
        }), "t1");
        assertThat(gems()).as("the other purchase covers it, free currency is left alone").containsExactly(0, 40, 0);

        spend(GEM, 40);
        refund(refunds(b -> {
            b.coveredBy = Set.of(LotKind.PAID);
            return b;
        }), "t2");
        assertThat(gems()).as("t2 had paid for the debt").containsExactly(0, 0, 100);
        earn(25);
        assertThat(gems()).as("only paid currency covers").containsExactly(0, 25, 100);
    }

    @Test
    void expiredCurrencyIsNotOwed() {
        buy("t1", "gems_100");
        // the lot was granted without expiry; a purchase ref with an expiring bonus stands in for prepaid rules
        CreditOutcome bought = buy("t2", "gems_100");
        runner.inPlayerTransaction(player, tx -> wallet.grant(tx, new Grant(GEM, new org.opengacha.common.value.Amount(9), LotKind.FREE,
                SourceType.IAP, new SourceRef("iap:" + bought.purchaseId() + ":bonus"), Platform.APPLE, null, null)
                .expiringAt(START.plusSeconds(60))));
        clock.set(START.plusSeconds(120));
        runner.inPlayerTransaction(player, wallet::expire);

        refund(refunds(), "t2");
        assertThat(gems()).containsExactly(100, 0, 0);
    }

    @Test
    void flagOnlyLetsTheSpentPartGo() {
        buy("t1", "gems_100");
        spend(GEM, 70);

        refund(refunds(b -> {
            b.mode = RefundPolicy.Mode.FLAG_ONLY;
            return b;
        }), "t1");

        assertThat(gems()).containsExactly(0, 0, 0);
        assertThat(flagged()).isTrue();
        assertThat(disabled()).isFalse();
    }

    @Test
    void duplicatesPartialAndUnmatchedRefunds() {
        Refunds refunds = refunds();
        buy("t1", "gems_100");
        StoreNotification notification = new StoreNotification(StoreNotification.Kind.REFUND, "same", "t1", START);
        int stored = runner.inTransaction(dsl -> refunds.receive(dsl, Platform.APPLE, List.of(notification, notification)));
        assertThat(stored).isEqualTo(1);
        process(refunds);
        refund(refunds, "t1", StoreNotification.Kind.CHARGEBACK);
        assertThat(outcomes()).containsExactly("REVERSED", "DUPLICATE");
        assertThat(flagged()).isFalse();

        buy("t2", "gems_100");
        refund(refunds, "t2", StoreNotification.Kind.PARTIAL_REFUND);
        assertThat(gems()).containsExactly(100, 0, 0);
        assertThat(flagged()).isTrue();

        refund(refunds, "t3");
        assertThat(outcomes()).containsExactly("REVERSED", "DUPLICATE", "FLAGGED", null);
        assertThat(refunds.processDue(10, (id, e) -> {})).as("waits before it looks again").isZero();
        clock.set(clock.instant().plus(Refunds.UNMATCHED_FOR));
        process(refunds);
        assertThat(outcomes()).last().isEqualTo("UNMATCHED");
    }

    @Test
    void concurrentProcessingReversesOnce() throws Exception {
        Refunds refunds = refunds();
        buy("t1", "gems_100");
        spend(GEM, 60);
        runner.inTransaction(dsl -> refunds.receive(dsl, Platform.APPLE, List.of(
                new StoreNotification(StoreNotification.Kind.REFUND, "a", "t1", START),
                new StoreNotification(StoreNotification.Kind.CHARGEBACK, "b", "t1", START))));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> workers = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                workers.add(pool.submit(() -> process(refunds)));
            }
            for (Future<?> worker : workers) {
                worker.get();
            }
        }
        assertThat(gems()).containsExactly(0, 0, 60);
        assertThat(outcomes()).containsExactlyInAnyOrder("REVERSED", "DUPLICATE");
    }

    @Test
    void aFailureIsRetriedAndDoesNotHoldUpOthers() {
        java.util.concurrent.atomic.AtomicBoolean fail = new java.util.concurrent.atomic.AtomicBoolean(true);
        SeededRandom working = new SeededRandom(9);
        Wallet flaky = new Wallet(clock, new org.opengacha.common.random.RandomSource() {
            @Override
            public long nextLong() {
                if (fail.get()) {
                    throw new IllegalStateException("broken");
                }
                return working.nextLong();
            }

            @Override
            public int nextInt(int bound) {
                return working.nextInt(bound);
            }
        });
        Refunds broken = new Refunds(runner, clock, flaky, accounts, policy(b -> b));
        buy("t1", "gems_100");
        List<Long> failed = new ArrayList<>();
        runner.inTransaction(dsl -> broken.receive(dsl, Platform.APPLE,
                List.of(new StoreNotification(StoreNotification.Kind.REFUND, "a", "t1", START))));
        broken.processDue(10, (id, e) -> failed.add(id));
        assertThat(failed).hasSize(1);
        assertThat(gems()).as("nothing half done").containsExactly(100, 0, 0);

        fail.set(false);
        clock.set(START.plus(Duration.ofMinutes(1)));
        process(broken);
        assertThat(gems()).containsExactly(0, 0, 0);
    }

    // ---------------------------------------------------------------- incidents, grace, repeats

    @Test
    void refundsCloseTogetherAreOneIncident() {
        Refunds refunds = refunds(b -> {
            b.threshold = 2;
            b.grace = Duration.ofDays(30);
            return b;
        });
        buy("t1", "gems_100");
        buy("t2", "gems_100");
        buy("t3", "gems_100");
        spend(GEM, 300);

        refund(refunds, "t1");
        clock.set(START.plus(Duration.ofHours(71)));
        refund(refunds, "t2");
        assertThat(gems()).containsExactly(0, 0, 200);
        assertThat(flagged()).as("one incident so far").isFalse();
        assertThat(log()).containsOnlyOnce("GRACE_STARTED");
        assertThat(runner.inTransaction(dsl -> refunds.status(dsl, player)).graceEndsAt()).isEqualTo(START.plus(Duration.ofDays(30)));

        clock.set(START.plus(Duration.ofHours(72)));
        refund(refunds, "t3");
        assertThat(log()).contains("INCIDENT_DURING_DEBT", "REPEAT_THRESHOLD").containsOnlyOnce("GRACE_STARTED");
        assertThat(flagged()).isTrue();
        assertThat(runner.inTransaction(dsl -> refunds.status(dsl, player)).graceEndsAt()).as("no extra time")
                .isEqualTo(START.plus(Duration.ofDays(30)));
    }

    @Test
    void reversingThePurchaseThatCoveredTheDebtIsANewIncident() {
        Refunds refunds = refunds(b -> {
            b.duringDebt = RefundPolicy.Action.DISABLE_ACCOUNT;
            return b;
        });
        buy("t1", "gems_100");
        spend(GEM, 100);
        refund(refunds, "t1");
        clock.set(START.plus(Duration.ofHours(1)));
        buy("t2", "gems_100");
        assertThat(gems()).containsExactly(0, 0, 0);

        clock.set(START.plus(Duration.ofHours(2)));
        refund(refunds, "t2");

        assertThat(gems()).containsExactly(0, 0, 100);
        assertThat(disabled()).isTrue();
        assertThat(log()).contains("INCIDENT_DURING_DEBT", "DISABLED");
    }

    @Test
    void repeatsCountOnlyWhatThePolicySays() {
        Refunds refunds = refunds(b -> {
            b.threshold = 2;
            b.repeatWindow = Duration.ofDays(100);
            b.counts = Set.of(StoreNotification.Kind.CHARGEBACK);
            b.repeat = RefundPolicy.Action.DISABLE_ACCOUNT;
            return b;
        });
        for (int i = 0; i < 4; i++) {
            buy("t" + i, "gems_100");
        }
        refund(refunds, "t0", StoreNotification.Kind.CHARGEBACK);
        clock.set(START.plus(Duration.ofDays(50)));
        refund(refunds, "t1", StoreNotification.Kind.REFUND);
        clock.set(START.plus(Duration.ofDays(110)));
        refund(refunds, "t2", StoreNotification.Kind.CHARGEBACK);
        assertThat(disabled()).as("a refund does not count, the first chargeback is too old").isFalse();
        clock.set(START.plus(Duration.ofDays(150)));
        refund(refunds, "t3", StoreNotification.Kind.CHARGEBACK);
        assertThat(disabled()).isTrue();
    }

    @Test
    void theGracePeriodWarnsThenDisables() {
        Refunds refunds = refunds(b -> {
            b.grace = Duration.ofDays(30);
            return b;
        });
        buy("t1", "gems_100");
        spend(GEM, 100);
        refund(refunds, "t1");
        assertThat(refunds.runGrace(10)).isZero();
        assertThat(runner.inTransaction(dsl -> refunds.status(dsl, player)).endingSoon()).isFalse();

        clock.set(START.plus(Duration.ofDays(27)));
        assertThat(refunds.runGrace(10)).isEqualTo(1);
        assertThat(refunds.runGrace(10)).as("warned once").isZero();
        assertThat(runner.inTransaction(dsl -> refunds.status(dsl, player)).endingSoon()).isTrue();
        assertThat(disabled()).isFalse();

        clock.set(START.plus(Duration.ofDays(30)));
        refunds.runGrace(10);
        assertThat(disabled()).isTrue();
        assertThat(refunds.runGrace(10)).isZero();
        assertThat(log()).endsWith("GRACE_STARTED", "GRACE_WARNING", "GRACE_EXPIRED", "DISABLED");
    }

    @Test
    void aCoveredDebtEndsTheGracePeriodQuietly() {
        Refunds refunds = refunds(b -> {
            b.grace = Duration.ofDays(30);
            return b;
        });
        buy("t1", "gems_100");
        spend(GEM, 100);
        refund(refunds, "t1");
        earn(100);

        // a later incident gets a full grace period of its own
        clock.set(START.plus(Duration.ofDays(20)));
        buy("t2", "gems_100");
        spend(GEM, 100);
        refund(refunds, "t2");
        assertThat(runner.inTransaction(dsl -> refunds.status(dsl, player)).graceEndsAt()).isEqualTo(START.plus(Duration.ofDays(50)));

        earn(100);
        clock.set(START.plus(Duration.ofDays(50)));
        refunds.runGrace(10);
        assertThat(disabled()).isFalse();
        assertThat(log()).endsWith("GRACE_COVERED");
    }

    @Test
    void policiesAreChecked() {
        assertThatIllegalArgumentException().isThrownBy(() -> new DebtTerms(Set.of(LotKind.FREE), Set.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> policy(b -> {
            b.grace = Duration.ZERO;
            return b;
        }));
        assertThatIllegalArgumentException().isThrownBy(() -> policy(b -> {
            b.counts = Set.of(StoreNotification.Kind.PARTIAL_REFUND);
            return b;
        }));
    }
}
