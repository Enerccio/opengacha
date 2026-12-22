package org.opengacha.shop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.catalog.ImportReport;
import org.opengacha.catalog.RateTableVersions;
import org.opengacha.catalog.ShopVersions;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.value.Amount;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.VersionRef;
import org.opengacha.engine.event.Funding;
import org.opengacha.inventory.AcquisitionOutcome;
import org.opengacha.inventory.Inventory;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.SeededRandom;
import org.opengacha.testing.TestData;
import org.opengacha.wallet.Grant;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Wallet;

/** Exchange shops against the example configuration, for a player in asia (daily reset 04:00 Tokyo, 19:00 UTC). */
@PersistenceTest
class ShopsTest {

    private static final List<String> EXAMPLES = List.of("catalog.yaml", "limited_char.yaml", "limited_duo.yaml",
            "limited_spark.yaml", "limited_weapon.yaml", "rewards.yaml", "standard.yaml", "banners.yaml",
            "currencies.yaml", "acquisition.yaml", "shop.yaml");
    private static final Actor ALICE = new Actor("alice");
    private static final Actor BOB = new Actor("bob");
    private static final String SHOP = "exchange_shop";
    private static final VersionRef SHOP_V1 = new VersionRef(SHOP, 1);
    private static final VersionRef SHOP_V2 = new VersionRef(SHOP, 2);
    private static final ItemId ARIA = new ItemId("char_aria");
    private static final CurrencyId SPARK = new CurrencyId("spark_limited");
    private static final CurrencyId STAR = new CurrencyId("exchange_star");
    private static final CurrencyId DUST = new CurrencyId("exchange_dust");
    private static final CurrencyId TICKET = new CurrencyId("ticket_limited");

    private TransactionRunner runner;
    private MutableClock clock;
    private CatalogImport importer;
    private ShopVersions versions;
    private Wallet wallet;
    private Shops shops;
    private PlayerId player;
    private int refs;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        this.clock = clock;
        clock.set(Instant.parse("2027-01-01T00:00:00Z"));
        data.region("europe", "Europe/Berlin");
        RegionId asia = data.region("asia", "Asia/Tokyo");
        data.region("china", "Asia/Shanghai");
        RateTableVersions tables = new RateTableVersions(clock);
        Banners banners = new Banners(clock, tables, List.of(Funding.of("premium_paid", 160)));
        importer = new CatalogImport(clock);
        versions = new ShopVersions(clock);
        importBundle(UnaryOperator.identity());
        runner.inTransaction(dsl -> {
            tables.approve(dsl, new VersionRef("limited_char", 1), BOB);
            tables.publish(dsl, new VersionRef("limited_char", 1), BOB, null);
            banners.approve(dsl, new BannerId("limited_aria_2027_01"), BOB);
            banners.publish(dsl, new BannerId("limited_aria_2027_01"), BOB);
            return null;
        });
        publish(SHOP_V1);
        clock.set(Instant.parse("2027-01-20T00:00:00Z")); // the banner is live in asia
        wallet = new Wallet(clock, new SeededRandom(1));
        shops = new Shops(clock, new SeededRandom(2), versions, banners, wallet, new Inventory(clock, wallet),
                new org.opengacha.pricing.PlayerPolicies(clock, new org.opengacha.account.Accounts(clock, new SeededRandom(7)),
                new org.opengacha.catalog.CatalogDocuments(clock), versions));
        player = data.player(asia);
    }

    private ImportReport importBundle(UnaryOperator<String> changeShop) {
        List<ConfigSource> sources = new ArrayList<>();
        for (String name : EXAMPLES) {
            try (InputStream in = ShopsTest.class.getResourceAsStream("/opengacha/examples/" + name)) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                sources.add(new ConfigSource(name, name.equals("shop.yaml") ? changeShop.apply(text) : text));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        LoadedConfig config = ConfigLoader.load(sources);
        return runner.inTransaction(dsl -> importer.importConfig(dsl, config, ALICE));
    }

    private void publish(VersionRef ref) {
        runner.inTransaction(dsl -> {
            versions.approve(dsl, ref, BOB);
            versions.publish(dsl, ref, BOB);
            return null;
        });
    }

    private void give(CurrencyId currency, long amount) {
        runner.inPlayerTransaction(player, tx -> wallet.grant(tx, Grant.free(currency, amount, SourceType.EVENT, new SourceRef("event-" + ++refs))));
    }

    private Purchase buy(String offer, ItemId choice, int quantity) {
        return runner.inPlayerTransaction(player, tx -> shops.buy(tx, SHOP, offer, choice, quantity));
    }

    private long balance(CurrencyId currency) {
        return runner.inTransaction(dsl -> wallet.spendable(dsl, player, currency)).value();
    }

    private OfferView offer(String id) {
        List<OfferView> offers = runner.inTransaction(dsl -> shops.offers(dsl, player));
        return offers.stream().filter(o -> o.offer().id().equals(id)).findFirst().orElseThrow();
    }

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    @Test
    void whoOptedOutCannotTurnPaidCurrencyIntoPulls() {
        importBundle(text -> text.replace("version: 1", "version: 2")
                .replace("currency: exchange_dust, amount: 300", "currency: premium, amount: 160")
                .replace("currency: exchange_star, amount: 180", "currency: premium, amount: 180"));
        publish(new VersionRef("exchange_shop", 2));
        CurrencyId premium = new CurrencyId("premium");
        runner.inPlayerTransaction(player, tx -> wallet.grant(tx, Grant.paid(premium, 400, new SourceRef("order"),
                org.opengacha.wallet.Platform.WEB, org.opengacha.common.value.Money.of(1, "USD"))));
        runner.inPlayerTransaction(player, tx -> new org.opengacha.account.Accounts(clock, new SeededRandom(7)).optOutOfPaidRandom(tx, true));

        assertThat(error(() -> buy("dust_ticket", null, 1))).isInstanceOf(DomainError.Restricted.class);
        assertThat(buy("star_standard_5", null, 1).spend().paid().value()).as("an item is no gamble").isEqualTo(180);
        give(premium, 160);
        assertThat(buy("dust_ticket", null, 1).spend().free().value()).isEqualTo(160);
    }

    @Test
    void aDebtBlocksTheShopOnlyIfThePolicySaysSo() {
        give(DUST, 600);
        for (var block : org.opengacha.wallet.DebtBlock.values()) {
            var terms = new org.opengacha.wallet.DebtTerms(java.util.Set.of(org.opengacha.wallet.LotKind.PAID), java.util.Set.of(block));
            runner.inPlayerTransaction(player, tx -> wallet.addDebt(tx, STAR, 1, terms, new SourceRef("refund:" + block)));
            if (block == org.opengacha.wallet.DebtBlock.EXCHANGE_SHOP) {
                assertThat(error(() -> buy("dust_ticket", null, 1))).isInstanceOf(DomainError.InDebt.class);
            } else {
                assertThat(buy("dust_ticket", null, 1).quantity()).isEqualTo(1);
            }
        }
    }

    @Test
    void sparkBuysAFeaturedItemOfTheLiveBanner() {
        give(SPARK, 250);
        OfferView before = offer("spark_featured");
        assertThat(before.available()).isTrue();
        assertThat(before.choices()).containsExactly(ARIA);
        assertThat(before.remaining()).isEqualTo(1);

        assertThat(error(() -> buy("spark_featured", null, 1)))
                .isEqualTo(new DomainError.Validation("item", "choose one of [char_aria]"));
        Purchase purchase = buy("spark_featured", ARIA, 1);

        assertThat(purchase.item()).isEqualTo(ARIA);
        assertThat(purchase.acquisitions()).singleElement()
                .satisfies(acquired -> assertThat(acquired.outcome()).isEqualTo(AcquisitionOutcome.NEW));
        assertThat(purchase.spend().free()).isEqualTo(new Amount(200));
        assertThat(balance(SPARK)).isEqualTo(50);
        assertThat(offer("spark_featured").remaining()).isZero();
        assertThat(offer("spark_featured").available()).isFalse();
        assertThat(error(() -> buy("spark_featured", ARIA, 1))).isEqualTo(new DomainError.Conflict(
                "Offer exchange_shop/spark_featured is limited to 1; 1 already bought"));

        List<PurchaseSummary> history = runner.inTransaction(dsl -> shops.history(dsl, player, 10));
        assertThat(history).singleElement().satisfies(summary -> {
            assertThat(summary.item()).isEqualTo("char_aria");
            assertThat(summary.priceAmount()).isEqualTo(200);
        });
    }

    @Test
    void availabilityFollowsTheBannerAndTheWindow() {
        give(SPARK, 200);
        give(STAR, 180);
        clock.set(Instant.parse("2027-03-01T00:00:00Z")); // the banner has ended
        assertThat(offer("spark_featured").available()).isFalse();
        assertThat(error(() -> buy("spark_featured", ARIA, 1))).isEqualTo(new DomainError.Conflict(
                "Offer exchange_shop/spark_featured is not available: banner limited_aria_2027_01 is not live"));
        clock.set(Instant.parse("2027-07-01T00:00:00Z"));
        assertThat(error(() -> buy("star_standard_5", null, 1))).isEqualTo(new DomainError.Conflict(
                "Offer exchange_shop/star_standard_5 is not available: it closed at 2027-07-01T00:00:00Z"));
        assertThat(balance(SPARK)).isEqualTo(200);
        assertThat(balance(STAR)).isEqualTo(180);
    }

    @Test
    void limitsResetAtTheRegionsDailyReset() {
        give(DUST, 300 * 7);
        Purchase five = buy("dust_ticket", null, 5);
        assertThat(five.granted().granted()).isEqualTo(new Amount(5));
        assertThat(balance(TICKET)).isEqualTo(5);
        assertThat(error(() -> buy("dust_ticket", null, 1))).isEqualTo(new DomainError.Conflict(
                "Offer exchange_shop/dust_ticket is limited to 5 per day; 5 already bought"));

        clock.set(Instant.parse("2027-01-20T18:59:59Z")); // 03:59:59 in Tokyo: still the same day
        assertThat(offer("dust_ticket").remaining()).isZero();
        clock.set(Instant.parse("2027-01-20T19:00:00Z")); // 04:00 in Tokyo: a new day
        assertThat(offer("dust_ticket").remaining()).isEqualTo(5);
        buy("dust_ticket", null, 2);
        assertThat(balance(TICKET)).isEqualTo(7);
        assertThat(balance(DUST)).isZero();
        assertThat(error(() -> buy("dust_ticket", null, 1)))
                .isEqualTo(new DomainError.InsufficientFunds(DUST, new Amount(300), Amount.ZERO));
    }

    @Test
    void aSecondCopyIsADuplicateAsFromAPull() {
        give(STAR, 360);
        assertThat(buy("star_standard_5", null, 1).acquisitions().getFirst().outcome()).isEqualTo(AcquisitionOutcome.NEW);
        assertThat(error(() -> buy("star_standard_5", null, 1))).isEqualTo(new DomainError.Conflict(
                "Offer exchange_shop/star_standard_5 is limited to 1 per month; 1 already bought"));
        clock.set(Instant.parse("2027-02-01T00:00:00Z")); // after the monthly reset in Tokyo
        Purchase second = buy("star_standard_5", null, 1);
        assertThat(second.acquisitions().getFirst().outcome()).isEqualTo(AcquisitionOutcome.DUPLICATE);
        assertThat(balance(STAR)).isEqualTo(10); // the duplicate grants 10 stars
        assertThat(error(() -> buy("star_standard_5", ARIA, 1)))
                .isEqualTo(new DomainError.Validation("item", "this offer sells only char_a"));
    }

    @Test
    void aNewVersionChangesThePriceAndKeepsTheLimits() {
        give(DUST, 300 * 5 + 250 * 2);
        buy("dust_ticket", null, 5);
        // a changed published version is refused; a new version is a draft until published
        assertThat(error(() -> importBundle(text -> text.replace("amount: 300", "amount: 250")))).isInstanceOf(DomainError.Conflict.class);
        ImportReport report = importBundle(text -> text.replace("version: 1", "version: 2").replace("amount: 300", "amount: 250"));
        assertThat(report.created()).contains("shop exchange_shop v2");
        assertThat(offer("dust_ticket").version()).isEqualTo(1);
        assertThat(error(() -> runner.inTransaction(dsl -> {
            versions.approve(dsl, SHOP_V2, ALICE);
            return null;
        }))).isInstanceOf(DomainError.Forbidden.class);
        publish(SHOP_V2);

        assertThat(offer("dust_ticket").version()).isEqualTo(2);
        assertThat(offer("dust_ticket").remaining()).isZero(); // the limit carries over
        clock.set(Instant.parse("2027-01-21T00:00:00Z"));
        assertThat(buy("dust_ticket", null, 2).spend().free()).isEqualTo(new Amount(500));
        // the old version re-imported unchanged changes nothing
        assertThat(importBundle(UnaryOperator.identity()).unchanged()).contains("shop exchange_shop v1");
    }

    @Test
    void parallelPurchasesRespectTheLimit() throws Exception {
        give(SPARK, 300);
        AtomicInteger bought = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(3)) {
            for (int i = 0; i < 3; i++) {
                futures.add(pool.submit(() -> {
                    try {
                        buy("spark_featured", ARIA, 1);
                        bought.incrementAndGet();
                    } catch (DomainException e) {
                        refused.incrementAndGet();
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        }
        assertThat(bought.get()).isEqualTo(1);
        assertThat(refused.get()).isEqualTo(2);
        assertThat(balance(SPARK)).isEqualTo(100);
    }
}
