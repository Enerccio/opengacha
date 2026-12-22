package org.opengacha.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.opengacha.persistence.jooq.Tables.CATALOG_DOCUMENT;
import static org.opengacha.persistence.jooq.Tables.STORE_PURCHASE;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.account.AccountAdministration;
import org.opengacha.account.Accounts;
import org.opengacha.account.AgeStatus;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.catalog.ShopVersions;
import org.opengacha.catalog.VersionState;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.value.Money;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.JurisdictionPoliciesDef.EstimateMethod;
import org.opengacha.config.StoreProductsDef.Store;
import org.opengacha.config.VersionRef;
import org.opengacha.config.VersionedDocument.Kind;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.SeededRandom;
import org.opengacha.testing.TestData;

/** The document lifecycle, what applies to whom, and what purchases were worth. */
@PersistenceTest
class PlayerPoliciesTest {

    private static final Actor ALICE = new Actor("alice");
    private static final Actor BOB = new Actor("bob");
    private static final CurrencyId GEM = new CurrencyId("gem");
    private static final String POLICIES = """
            jurisdiction_policies:
              version: 1
              policies:
                DEFAULT: { show_money_estimate: off }
                EU: { show_money_estimate: required, money_estimate_method: smallest_pack,
                      minors: { paid_currency: disabled_unless_guardian_consent, paid_random_rewards: disabled } }
                NORDIC: { countries: [SE, NO], minors: { paid_random_rewards: disabled_unless_guardian_consent, unknown_age: minor } }
            """;

    private TransactionRunner runner;
    private MutableClock clock;
    private CatalogDocuments documents;
    private CatalogImport importer;
    private ShopVersions shops;
    private Accounts accounts;
    private PlayerPolicies policies;
    private PlayerId player;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        this.clock = clock;
        clock.set(Instant.parse("2027-01-15T00:00:00Z"));
        documents = new CatalogDocuments(clock);
        importer = new CatalogImport(clock);
        shops = new ShopVersions(clock);
        accounts = new Accounts(clock, new SeededRandom(3));
        policies = new PlayerPolicies(clock, accounts, documents, shops);
        player = data.player();
    }

    private void publishAll() {
        runner.inTransaction(dsl -> {
            importer.importConfig(dsl, PriceBookTest.CONFIG, ALICE);
            importer.importConfig(dsl, ConfigLoader.load(new ConfigSource("p.yaml", POLICIES)), ALICE);
            for (Kind kind : List.of(Kind.PRICE_CATALOG, Kind.JURISDICTION_POLICIES)) {
                int version = kind == Kind.PRICE_CATALOG ? 7 : 1;
                documents.approve(dsl, kind, version, BOB);
                documents.publish(dsl, kind, version, BOB);
            }
            shops.approve(dsl, new VersionRef("shop", 1), BOB);
            shops.publish(dsl, new VersionRef("shop", 1), BOB);
            return null;
        });
    }

    private PlayerTerms terms(@Nullable String jurisdiction, @Nullable String store, AgeStatus age, boolean consent, MoneyContext money) {
        return runner.inTransaction(dsl -> policies.terms(dsl, new PlayerPolicies.Subject(jurisdiction, store, age, consent, false), money));
    }

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    @Test
    void nothingPublishedRestrictsNothing() {
        PlayerTerms terms = runner.inTransaction(dsl -> policies.terms(dsl, player, MoneyContext.UNKNOWN));
        assertThat(terms.paidRandomRewards()).isTrue();
        assertThat(terms.paidCurrency()).isTrue();
        assertThat(terms.prices()).isNull();
        assertThat(terms.estimate(GEM, 1)).isEmpty();
    }

    @Test
    void documentsNeedTwoPeopleAndThenFreeze() {
        runner.inTransaction(dsl -> importer.importConfig(dsl, PriceBookTest.CONFIG, ALICE));
        assertThat(error(() -> runner.inTransaction(dsl -> {
            documents.approve(dsl, Kind.PRICE_CATALOG, 7, ALICE);
            return null;
        }))).isInstanceOf(DomainError.Forbidden.class);
        runner.inTransaction(dsl -> {
            documents.approve(dsl, Kind.PRICE_CATALOG, 7, BOB);
            return null;
        });

        // a changed import sends it back to draft
        var changed = ConfigLoader.load(new ConfigSource("c.yaml", """
                currencies: { gem: { kind: premium } }
                store_products: { version: 2, products: { small: { store_ids: { apple: s }, grants: { gem_paid: 60 } } } }
                price_catalog: { version: 7, default_currency: EUR, packs: { small: { prices: { apple: { EUR: 109 } } } } }
                """));
        assertThat(runner.inTransaction(dsl -> importer.importConfig(dsl, changed, ALICE)).updated()).contains("price catalog v7");
        VersionState state = runner.inTransaction(dsl -> documents.state(dsl, Kind.PRICE_CATALOG, 7));
        assertThat(state).isEqualTo(VersionState.DRAFT);
        assertThat(runner.inTransaction(dsl -> documents.prices(dsl)).isPresent()).as("a draft is not in force").isFalse();

        runner.inTransaction(dsl -> {
            documents.approve(dsl, Kind.PRICE_CATALOG, 7, BOB);
            documents.publish(dsl, Kind.PRICE_CATALOG, 7, BOB);
            return null;
        });
        assertThat(runner.inTransaction(dsl -> importer.importConfig(dsl, changed, ALICE)).unchanged()).contains("price catalog v7");
        assertThatThrownBy(() -> runner.inTransaction(dsl -> dsl.update(CATALOG_DOCUMENT).set(CATALOG_DOCUMENT.CONTENT, "{}").execute()))
                .hasStackTraceContaining("a published version is frozen");
    }

    @Test
    void theHomeCountryDecides() {
        publishAll();
        PlayerTerms german = terms("DE", "US", AgeStatus.MINOR, false, MoneyContext.UNKNOWN);
        assertThat(german.policy().id()).isEqualTo("EU");
        assertThat(german.paidCurrency()).isFalse();
        assertThat(german.paidRandomRewards()).isFalse();
        assertThat(german.shown(GEM, 160).method()).isEqualTo(EstimateMethod.SMALLEST_PACK);
        PlayerTerms consented = terms("DE", null, AgeStatus.MINOR, true, MoneyContext.UNKNOWN);
        assertThat(consented.paidCurrency()).isTrue();
        assertThat(consented.paidRandomRewards()).as("no consent helps").isFalse();
        assertThat(terms("DE", null, AgeStatus.UNKNOWN, false, MoneyContext.UNKNOWN).paidRandomRewards()).isTrue();

        assertThat(terms("SE", null, AgeStatus.UNKNOWN, false, MoneyContext.UNKNOWN)).satisfies(swedish -> {
            assertThat(swedish.policy().id()).as("a named group wins over the EU").isEqualTo("NORDIC");
            assertThat(swedish.minor()).isTrue();
            assertThat(swedish.paidRandomRewards()).isFalse();
        });
        assertThat(terms("SE", null, AgeStatus.MINOR, true, MoneyContext.UNKNOWN).paidRandomRewards()).isTrue();

        PlayerTerms elsewhere = terms(null, "US", AgeStatus.ADULT, false, MoneyContext.UNKNOWN);
        assertThat(elsewhere.country()).as("the storefront, while the home is unknown").isEqualTo("US");
        assertThat(elsewhere.policy().id()).isEqualTo("DEFAULT");
        assertThat(elsewhere.shown(GEM, 160)).as("hidden").isNull();
        assertThat(elsewhere.estimate(GEM, 160)).as("but computed").isPresent();
    }

    @Test
    void theStoreDecidesTheCurrency() {
        publishAll();
        assertThat(money("DE", "JP", new MoneyContext(Store.APPLE, null))).isEqualTo("JPY");
        assertThat(money("DE", "JP", new MoneyContext(Store.GOOGLE, null))).as("no yen prices there").isEqualTo("EUR");
        assertThat(money("JP", null, new MoneyContext(Store.APPLE, "EUR"))).as("the client knows best").isEqualTo("EUR");
        assertThat(money("US", "US", new MoneyContext(Store.APPLE, "USD"))).as("the default").isEqualTo("EUR");
    }

    private String money(String home, @Nullable String store, MoneyContext context) {
        return terms(home, store, AgeStatus.ADULT, false, context).prices().moneyCurrency();
    }

    @Test
    void purchasesAreWorthWhatTheStoreOrTheCatalogSays() {
        publishAll();
        purchase("small", "APPLE", 1, 120L);
        purchase("big", "GOOGLE", 2, null);
        PurchaseValues values = new PurchaseValues(accounts, documents);

        assertThat(runner.inTransaction(dsl -> values.values(dsl, player)).values()).containsExactly(
                new PurchaseValues.Value(Money.of(120, "EUR"), false), new PurchaseValues.Value(Money.of(998, "EUR"), true));
        List<PurchaseValues.Average> averages = runner.inTransaction(dsl -> values.averages(dsl, player));
        assertThat(averages).singleElement().satisfies(average -> {
            assertThat(average.units()).isEqualTo(660);
            assertThat(average.perUnit()).as("1118 / 660").isEqualByComparingTo("1.6939");
            assertThat(average.derived()).isTrue();
        });
    }

    private void purchase(String product, String platform, int quantity, @Nullable Long price) {
        clock.set(clock.instant().plusSeconds(60));
        var at = clock.instant().atOffset(ZoneOffset.UTC);
        runner.inTransaction(dsl -> dsl.insertInto(STORE_PURCHASE)
                .set(STORE_PURCHASE.PURCHASE_ID, UUID.randomUUID())
                .set(STORE_PURCHASE.PLAYER_ID, player.value())
                .set(STORE_PURCHASE.REGION_ID, (short) player.region().value())
                .set(STORE_PURCHASE.PLATFORM, platform)
                .set(STORE_PURCHASE.STORE_TRANSACTION_ID, product)
                .set(STORE_PURCHASE.PRODUCTS_VERSION, 1)
                .set(STORE_PURCHASE.PRODUCT_ID, product)
                .set(STORE_PURCHASE.QUANTITY, quantity)
                .set(STORE_PURCHASE.PRICE_MINOR, price)
                .set(STORE_PURCHASE.PRICE_CURRENCY, price == null ? null : "EUR")
                .set(STORE_PURCHASE.SANDBOX, false)
                .set(STORE_PURCHASE.PURCHASED_AT, at)
                .set(STORE_PURCHASE.CREDITED_AT, at)
                .execute());
    }

    @Test
    void theReportCoversEveryPrice() {
        publishAll();
        List<PriceReport.Line> lines = runner.inTransaction(dsl ->
                new PriceReport(clock, shops).lines(dsl, documents.prices(dsl).orElseThrow(), EstimateMethod.NO_DISCOUNT));
        assertThat(lines).extracting(PriceReport.Line::what).contains("shop: ten", "shop: one", "shop: voucher").doesNotContain("shop: starred");
        assertThat(lines.stream().filter(l -> l.what().equals("shop: one") && l.platform() == Store.APPLE).toList()).hasSize(2).allSatisfy(line -> {
            assertThat(line.leftover()).as("three small packs").isZero();
            assertThat(line.flagged()).isFalse();
        });
    }

    @Test
    void choicesAndAttributesAreLogged() {
        AccountAdministration administration = new AccountAdministration(clock);
        runner.inPlayerTransaction(player, tx -> accounts.optOutOfPaidRandom(tx, true));
        runner.inPlayerTransaction(player, tx -> accounts.optOutOfPaidRandom(tx, true));
        runner.inPlayerTransaction(player, tx -> accounts.setStoreCountry(tx, "JP"));
        PlayerTerms terms = runner.inTransaction(dsl -> policies.terms(dsl, player, MoneyContext.UNKNOWN));
        assertThat(terms.optedOut()).isTrue();
        assertThat(terms.paidRandomRewards()).isFalse();
        assertThat(terms.country()).isEqualTo("JP");
        List<org.opengacha.account.AccountChange> log = runner.inTransaction(dsl -> administration.history(dsl, player));
        assertThat(log).extracting(change -> change.field()).containsExactly("paid_random_opt_out", "store_country");
    }
}
