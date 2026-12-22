package org.opengacha.gacha;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.opengacha.persistence.jooq.Tables.PITY_COUNTER;
import static org.opengacha.persistence.jooq.Tables.PULL;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.catalog.RateTableVersions;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.value.Amount;
import org.opengacha.common.value.Money;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.VersionRef;
import org.opengacha.engine.PityTrigger;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.event.RollKind;
import org.opengacha.engine.run.BatchResult;
import org.opengacha.engine.run.PityStates;
import org.opengacha.engine.run.PullRecord;
import org.opengacha.engine.run.PullRunner;
import org.opengacha.engine.run.PullSetup;
import org.opengacha.inventory.AcquisitionOutcome;
import org.opengacha.inventory.Inventory;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.SeededRandom;
import org.opengacha.testing.TestData;
import org.opengacha.wallet.Grant;
import org.opengacha.wallet.Platform;
import org.opengacha.wallet.Reconciliation;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Wallet;

/** The pull transaction against the example configuration: the limited character banner. */
@PersistenceTest
class GachaTest {

    private static final List<String> EXAMPLES = List.of("catalog.yaml", "limited_char.yaml", "limited_duo.yaml",
            "limited_spark.yaml", "limited_weapon.yaml", "rewards.yaml", "standard.yaml", "banners.yaml",
            "currencies.yaml", "acquisition.yaml", "store_products.yaml", "price_catalog.yaml");
    private static final Actor ALICE = new Actor("alice");
    private static final Actor BOB = new Actor("bob");
    private static final BannerId ARIA = new BannerId("limited_aria_2027_01");
    private static final VersionRef CHAR_V1 = new VersionRef("limited_char", 1);
    private static final CurrencyId PREMIUM = new CurrencyId("premium");
    private static final CurrencyId TICKET = new CurrencyId("ticket_limited");
    private static final CurrencyId SPARK = new CurrencyId("spark_limited");
    private static final PityPoolId LIMITED = new PityPoolId("limited_char");
    private static final long SEED = 2027;

    private TransactionRunner runner;
    private MutableClock clock;
    private TestData data;
    private Banners banners;
    private Wallet wallet;
    private Gacha gacha;
    private RegionId asia;
    private PlayerId player;
    private int refs;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        this.clock = clock;
        this.data = data;
        clock.set(Instant.parse("2027-01-01T00:00:00Z"));
        data.region("europe", "Europe/Berlin");
        asia = data.region("asia", "Asia/Tokyo");
        data.region("china", "Asia/Shanghai");
        RateTableVersions versions = new RateTableVersions(clock);
        banners = new Banners(clock, versions, List.of(Funding.of("premium_paid", 160)));
        runner.inTransaction(dsl -> new CatalogImport(clock).importConfig(dsl, bundle(), ALICE));
        runner.inTransaction(dsl -> {
            versions.approve(dsl, CHAR_V1, BOB);
            versions.publish(dsl, CHAR_V1, BOB, null);
            banners.approve(dsl, ARIA, BOB);
            banners.publish(dsl, ARIA, BOB);
            return null;
        });
        clock.set(Instant.parse("2027-01-20T00:00:00Z")); // live in asia
        wallet = new Wallet(clock, new SeededRandom(1));
        gacha = new Gacha(clock, new SeededRandom(SEED), new SeededRandom(99), banners, wallet, new Inventory(clock, wallet),
                new org.opengacha.pricing.PlayerPolicies(clock, new org.opengacha.account.Accounts(clock, new SeededRandom(7)),
                new org.opengacha.catalog.CatalogDocuments(clock), new org.opengacha.catalog.ShopVersions(clock)));
        player = data.player(asia);
    }

    private static LoadedConfig bundle() {
        List<ConfigSource> sources = new ArrayList<>();
        for (String name : EXAMPLES) {
            try (InputStream in = GachaTest.class.getResourceAsStream("/opengacha/examples/" + name)) {
                sources.add(new ConfigSource(name, new String(in.readAllBytes(), StandardCharsets.UTF_8)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return ConfigLoader.load(sources);
    }

    private void paid(long amount) {
        runner.inPlayerTransaction(player, tx -> wallet.grant(tx,
                Grant.paid(PREMIUM, amount, new SourceRef("order-" + ++refs), Platform.WEB, Money.of(1, "USD"))));
    }

    private void free(CurrencyId currency, long amount) {
        runner.inPlayerTransaction(player, tx -> wallet.grant(tx, Grant.free(currency, amount, SourceType.EVENT, new SourceRef("event-" + ++refs))));
    }

    private PullBatch pull(int count) {
        return runner.inPlayerTransaction(player, tx -> gacha.pull(tx, ARIA, count));
    }

    private long balance(CurrencyId currency) {
        return runner.inTransaction(dsl -> wallet.spendable(dsl, player, currency)).value();
    }

    private int rows() {
        return runner.inTransaction(dsl -> dsl.fetchCount(PULL));
    }

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    @Test
    void aTenPullPaysRollsRewardsAndRecordsEverything() {
        paid(1600);

        PullBatch batch = pull(10);

        assertThat(batch.payments()).singleElement().satisfies(payment -> {
            assertThat(payment.currency()).isEqualTo(PREMIUM);
            assertThat(payment.pulls()).isEqualTo(10);
            assertThat(payment.spend().paid()).isEqualTo(new Amount(1600));
        });
        assertThat(batch.pulls()).hasSize(10).allSatisfy(pull -> {
            assertThat(pull.kind()).isEqualTo(RollKind.MAIN);
            assertThat(pull.parentPullId()).isNull();
        });
        assertThat(batch.rates()).isEqualTo(CHAR_V1);
        assertThat(balance(PREMIUM)).isZero();
        // every paid pull earns a spark point (a reward rule)
        assertThat(balance(SPARK)).isEqualTo(10);

        // non-5★ rolls trigger a consolation roll on the cosmetic table
        List<PullResult> all = flatten(batch.pulls());
        for (PullResult pull : batch.pulls()) {
            if (pull.rarity() != 5) {
                assertThat(pull.secondary()).singleElement().satisfies(s -> {
                    assertThat(s.parentPullId()).isEqualTo(pull.pullId());
                    assertThat(s.kind()).isEqualTo(RollKind.SECONDARY);
                });
            }
        }
        assertThat(rows()).isEqualTo(all.size());
        // characters and weapons are acquired; the empty "nothing" result is not
        assertThat(all).allSatisfy(pull -> assertThat(pull.acquisition() == null).isEqualTo(pull.category().value().equals("nothing")));

        List<PullSummary> history = runner.inTransaction(dsl -> gacha.history(dsl, player, 100));
        assertThat(history).hasSize(all.size());
        assertThat(history).extracting(PullSummary::batchId).containsOnly(batch.batchId());

        List<Reconciliation.Mismatch> mismatches = runner.inTransaction(dsl -> new Reconciliation(clock).check(dsl));
        assertThat(mismatches).isEmpty();
    }

    /** Every roll, main and secondary, depth first. */
    private static List<PullResult> flatten(List<PullResult> pulls) {
        List<PullResult> all = new ArrayList<>();
        for (PullResult pull : pulls) {
            all.add(pull);
            all.addAll(flatten(pull.secondary()));
        }
        return all;
    }

    @Test
    void theServiceDrawsExactlyWhatThePureEngineDraws() {
        paid(160 * 30);
        List<PullResult> service = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            service.addAll(pull(10).pulls());
        }

        var view = runner.inTransaction(dsl -> banners.view(dsl, ARIA, asia, clock.instant()).orElseThrow());
        ConfiguredTable table = view.rates().table();
        PullSetup setup = new PullSetup(view.context(), table.table(), table.rules(), view.rates().catalog());
        SeededRandom random = new SeededRandom(SEED);
        PityStates states = PityStates.EMPTY;
        List<PullRecord> engine = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            BatchResult result = PullRunner.run(setup, states,
                    Collections.nCopies(10, List.of(Funding.of("premium_paid", 160))), random, null);
            engine.addAll(result.pulls());
            states = result.states();
        }

        assertThat(flatten(service).stream().map(p -> p.item().value() + "/" + p.pityTriggered()).toList()).isEqualTo(engine.stream().flatMap(r -> r.flatten().stream())
                .map(r -> r.event().result().item().value() + "/" + r.event().result().pityTriggered()).toList());
        PityStates saved = runner.inTransaction(dsl -> gacha.pity(dsl, player));
        assertThat(saved.get(LIMITED)).isEqualTo(states.get(LIMITED));
    }

    private void publishPrices() {
        var documents = new org.opengacha.catalog.CatalogDocuments(clock);
        runner.inTransaction(dsl -> {
            documents.approve(dsl, org.opengacha.config.VersionedDocument.Kind.PRICE_CATALOG, 1, BOB);
            documents.publish(dsl, org.opengacha.config.VersionedDocument.Kind.PRICE_CATALOG, 1, BOB);
            return null;
        });
    }

    @Test
    void theMoneyEstimateIsShownAndStoredPerPull() {
        publishPrices();
        paid(1600);
        PullBatch batch = pull(10);

        assertThat(batch.payments().getFirst().estimate().money()).as("the whole price, rounded once").isEqualTo(Money.of(2661, "EUR"));
        var stored = runner.inTransaction(dsl -> dsl.selectFrom(PULL).where(PULL.ROLL_KIND.eq("MAIN")).fetch());
        assertThat(stored).hasSize(10).allSatisfy(row -> {
            assertThat(row.getEstimateMinor()).isEqualTo(266);
            assertThat(row.getEstimateCurrency()).isEqualTo("EUR");
            assertThat(row.getPriceCatalogVersion()).isEqualTo(1);
            assertThat(row.getEstimateShown()).isTrue();
        });
    }

    @Test
    void whoOptedOutPullsOnlyWithFreeCurrency() {
        var accounts = new org.opengacha.account.Accounts(clock, new SeededRandom(7));
        runner.inPlayerTransaction(player, tx -> accounts.optOutOfPaidRandom(tx, true));
        paid(1600);
        free(PREMIUM, 100);
        assertThat(error(() -> pull(1))).as("not mixed either").isInstanceOfSatisfying(DomainError.Restricted.class,
                restricted -> assertThat(restricted.rule()).isEqualTo("paid_random_rewards"));
        assertThat(error(() -> pull(10))).as("enough in all").isInstanceOf(DomainError.Restricted.class);
        free(PREMIUM, 60);
        assertThat(pull(1).payments().getFirst().spend().paid().value()).isZero();
        assertThat(balance(PREMIUM)).isEqualTo(1600);
        free(TICKET, 1);
        assertThat(pull(1).pulls()).hasSize(1);

        runner.inPlayerTransaction(player, tx -> accounts.optOutOfPaidRandom(tx, false));
        assertThat(pull(1).payments().getFirst().spend().paid().value()).isEqualTo(160);
    }

    @Test
    void aDebtBlocksPullsWhateverPaysForThem() {
        free(TICKET, 1);
        free(PREMIUM, 500);
        var terms = new org.opengacha.wallet.DebtTerms(java.util.Set.of(org.opengacha.wallet.LotKind.PAID),
                java.util.Set.of(org.opengacha.wallet.DebtBlock.PULL));
        runner.inPlayerTransaction(player, tx -> wallet.addDebt(tx, PREMIUM, 100, terms, new SourceRef("refund:1")));

        assertThat(error(() -> pull(1))).isInstanceOf(DomainError.InDebt.class);
        paid(100);
        assertThat(pull(1).pulls()).hasSize(1);
    }

    @Test
    void ticketsPayFirstAndFundingIsAttributedPerPull() {
        free(TICKET, 3);
        paid(1000);
        free(PREMIUM, 120);

        PullBatch batch = pull(10);

        assertThat(batch.payments()).extracting(Payment::currency, Payment::pulls).containsExactly(
                org.assertj.core.groups.Tuple.tuple(TICKET, 3), org.assertj.core.groups.Tuple.tuple(PREMIUM, 7));
        assertThat(balance(TICKET)).isZero();
        assertThat(balance(PREMIUM)).isEqualTo(1120 - 7 * 160);
        // pulls 1-3 by ticket, then free premium first (120 covers most of pull 4), then paid
        List<String> funding = runner.inTransaction(dsl -> dsl.select(PULL.FUNDING).from(PULL)
                .where(PULL.ROLL_KIND.eq("MAIN")).orderBy(PULL.INDEX_IN_BATCH).fetch(PULL.FUNDING));
        assertThat(funding).containsExactly("ticket_limited=1", "ticket_limited=1", "ticket_limited=1",
                "premium_free=120,premium_paid=40", "premium_paid=160", "premium_paid=160", "premium_paid=160",
                "premium_paid=160", "premium_paid=160", "premium_paid=160");
        List<Long> paidParts = runner.inTransaction(dsl -> dsl.select(PULL.FUNDED_PAID).from(PULL)
                .where(PULL.ROLL_KIND.eq("MAIN")).orderBy(PULL.INDEX_IN_BATCH).fetch(PULL.FUNDED_PAID));
        assertThat(paidParts).containsExactly(0L, 0L, 0L, 40L, 160L, 160L, 160L, 160L, 160L, 160L);
    }

    @Test
    void refusalsChangeNothing() {
        paid(1000);
        assertThat(error(() -> pull(10)))
                .isEqualTo(new DomainError.InsufficientFunds(PREMIUM, new Amount(1600), new Amount(1000)));
        assertThat(error(() -> pull(5))).isEqualTo(new DomainError.Validation("count", "must be one of [1, 10]"));
        assertThat(error(() -> runner.inPlayerTransaction(player, tx -> gacha.pull(tx, new BannerId("nope"), 1))))
                .isEqualTo(new DomainError.NotFound("banner", "nope"));
        clock.set(Instant.parse("2027-03-01T00:00:00Z"));
        assertThat(error(() -> pull(1))).isEqualTo(new DomainError.Conflict("Banner limited_aria_2027_01 is not open (ended)"));

        assertThat(rows()).isZero();
        assertThat(balance(PREMIUM)).isEqualTo(1000);
        int counters = runner.inTransaction(dsl -> dsl.fetchCount(PITY_COUNTER));
        assertThat(counters).isZero();
    }

    @Test
    void pityCarriesAcrossRequestsUpToHardPity() {
        paid(160 * 90);
        int sinceFive = 0;
        int longest = 0;
        for (int i = 0; i < 90; i++) {
            PullResult pull = pull(1).pulls().getFirst();
            sinceFive = pull.rarity() == 5 ? 0 : sinceFive + 1;
            longest = Math.max(longest, sinceFive);
        }
        // the example table's 5★ hard pity is 90: never 90 misses in a row
        assertThat(longest).isLessThan(90);
        PityStates saved = runner.inTransaction(dsl -> gacha.pity(dsl, player));
        assertThat(saved.get(LIMITED).values()).isNotEmpty();
        List<PullSummary> history = runner.inTransaction(dsl -> gacha.history(dsl, player, 500));
        assertThat(history.stream().filter(p -> p.kind() == RollKind.MAIN)).hasSize(90);
        assertThat(history.stream().filter(p -> p.rarity() == 5 && p.kind() == RollKind.MAIN).count()).isPositive();
        assertThat(history).filteredOn(p -> p.pityTriggered() != PityTrigger.NONE).isNotEmpty();
        assertThat(saved.get(LIMITED).get(new CounterKey("since_5"))).isEqualTo(sinceFive);
    }

    @Test
    void repeatsAreDuplicates() {
        paid(160 * 100);
        List<PullResult> pulls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            pulls.addAll(pull(10).pulls());
        }
        // 4★ items repeat within 100 pulls: some are duplicates
        assertThat(pulls).extracting(p -> p.acquisition() == null ? null : p.acquisition().outcome())
                .contains(AcquisitionOutcome.NEW, AcquisitionOutcome.DUPLICATE);
    }

    @Test
    void aPlayerAimsAtOneOfTheFeaturedItems() {
        BannerId weapons = new BannerId("weapon_2027_01");
        VersionRef rates = new VersionRef("limited_weapon", 1);
        runner.inTransaction(dsl -> {
            RateTableVersions versions = new RateTableVersions(clock);
            versions.approve(dsl, rates, BOB);
            versions.publish(dsl, rates, BOB, null);
            banners.approve(dsl, weapons, BOB);
            banners.publish(dsl, weapons, BOB);
            return null;
        });
        CurrencyId cost = runner.inTransaction(dsl -> banners.pricing(dsl, banners.view(dsl, weapons, asia, clock.instant()).orElseThrow().type()))
                .orElseThrow().cost().getLast().currency();
        free(cost, 1_000_000);
        ItemId halberd = new ItemId("wpn_halberd");
        ItemId bow = new ItemId("wpn_bow");
        BannerTarget none = runner.inTransaction(dsl -> gacha.target(dsl, player, weapons));
        assertThat(none.target()).isNull();
        assertThat(none.choices()).containsExactly(new BannerTarget.Choice(List.of(halberd, bow), 0, 1));
        assertThatExceptionOfType(DomainException.class).isThrownBy(() -> choose(weapons, new ItemId("hero_nobody")))
                .satisfies(e -> assertThat(e.error()).isInstanceOf(DomainError.Validation.class));
        assertThatExceptionOfType(DomainException.class).isThrownBy(() -> choose(ARIA, halberd)).as("no targets there")
                .satisfies(e -> assertThat(e.error()).isInstanceOf(DomainError.Conflict.class));

        assertThat(choose(weapons, halberd).target()).isEqualTo(halberd);
        int misses = 0;
        boolean sawGuarantee = false;
        for (int batch = 0; batch < 60; batch++) {
            PullBatch pulls = runner.inPlayerTransaction(player, tx -> gacha.pull(tx, weapons, 10));
            assertThat(pulls.target()).isEqualTo(halberd);
            for (PullResult pull : pulls.pulls()) {
                if (pull.rarity() == 5) {
                    if (misses == 1) {
                        assertThat(pull.item()).as("after one miss").isEqualTo(halberd);
                        sawGuarantee = true;
                    }
                    misses = pull.item().equals(halberd) ? 0 : misses + 1;
                }
            }
            assertThat(points(weapons)).isEqualTo(misses);
        }
        assertThat(sawGuarantee).isTrue();
        int stored = runner.inTransaction(dsl -> dsl.fetchCount(PULL, PULL.TARGET_ITEM_ID.eq("wpn_halberd")));
        assertThat(stored).isEqualTo(600);

        while (points(weapons) == 0) {
            runner.inPlayerTransaction(player, tx -> gacha.pull(tx, weapons, 1));
        }
        assertThat(choose(weapons, halberd).choices().getFirst().points()).as("the same target again").isEqualTo(1);
        assertThat(choose(weapons, bow).choices().getFirst().points()).as("another target").isZero();
        assertThat(choose(weapons, null).target()).isNull();
        PullBatch without = runner.inPlayerTransaction(player, tx -> gacha.pull(tx, weapons, 10));
        assertThat(without.target()).isNull();
    }

    private BannerTarget choose(BannerId banner, @org.jspecify.annotations.Nullable ItemId item) {
        return runner.inPlayerTransaction(player, tx -> gacha.chooseTarget(tx, banner, item));
    }

    private int points(BannerId banner) {
        return runner.inTransaction(dsl -> gacha.target(dsl, player, banner)).choices().getFirst().points();
    }

    @Test
    void parallelRequestsCannotSpendTheSameCurrencyTwice() throws Exception {
        paid(1600);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    try {
                        pull(10);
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
        assertThat(succeeded.get()).isEqualTo(1);
        assertThat(refused.get()).isEqualTo(3);
        assertThat(balance(PREMIUM)).isZero();
    }
}
