package org.opengacha.catalog;

import org.opengacha.common.id.Actor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.opengacha.persistence.jooq.Tables.BANNER_RATE_BINDING;
import static org.opengacha.persistence.jooq.Tables.BANNER_REGION_CHANGE;
import static org.opengacha.persistence.jooq.Tables.ITEM;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULES_VERSION;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULE_GRANT;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE_CHANGE;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE_RULE;
import static org.opengacha.persistence.jooq.Tables.RATE_TABLE_VERSION;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.jooq.DSLContext;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.id.Tag;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.PityDiff;
import org.opengacha.config.VersionRef;
import org.opengacha.engine.event.Funding;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.PostgresFixture;
import org.opengacha.testing.TestData;

/** Plan 5: the catalog lifecycle against a real database, connected as the restricted application role. */
@PersistenceTest
class CatalogTest {

    private static final List<String> EXAMPLES = List.of(
            "catalog.yaml", "limited_char.yaml", "limited_duo.yaml", "limited_spark.yaml", "limited_weapon.yaml",
            "rewards.yaml", "standard.yaml", "banners.yaml", "currencies.yaml", "acquisition.yaml");
    private static final Actor ALICE = new Actor("alice");
    private static final Actor BOB = new Actor("bob");
    private static final BannerId ARIA = new BannerId("limited_aria_2027_01");
    private static final VersionRef CHAR_V1 = new VersionRef("limited_char", 1);
    private static final VersionRef CHAR_V2 = new VersionRef("limited_char", 2);

    private TransactionRunner runner;
    private MutableClock clock;
    private CatalogImport importer;
    private RateTableVersions versions;
    private Banners banners;
    private RegionId europe;
    private RegionId asia;
    private RegionId china;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        this.clock = clock;
        clock.set(Instant.parse("2027-01-01T00:00:00Z"));
        europe = data.region("europe", "Europe/Berlin");
        asia = data.region("asia", "Asia/Tokyo");
        china = data.region("china", "Asia/Shanghai");
        importer = new CatalogImport(clock);
        versions = new RateTableVersions(clock);
        banners = new Banners(clock, versions, List.of(Funding.of("premium_paid", 160)));
    }

    // ---------------------------------------------------------------- helpers

    private static String example(String name) {
        try (InputStream in = CatalogTest.class.getResourceAsStream("/opengacha/examples/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The example bundle, optionally with one file changed and extra files added. */
    private static LoadedConfig bundle(String file, Function<String, String> change, ConfigSource... extra) {
        List<ConfigSource> sources = new ArrayList<>();
        for (String name : EXAMPLES) {
            String text = example(name);
            sources.add(new ConfigSource(name, name.equals(file) ? change.apply(text) : text));
        }
        sources.addAll(List.of(extra));
        return ConfigLoader.load(sources);
    }

    private static LoadedConfig bundle() {
        return bundle("", Function.identity());
    }

    /** limited_char as a new version with a change, in its own file. */
    private static ConfigSource charVersion(int version, String replace, String with) {
        String text = example("limited_char.yaml");
        String table = text.substring(text.indexOf("rate_table:"));
        String changed = table.replace("version: 1", "version: " + version).replace(replace, with);
        assertThat(changed).isNotEqualTo(table.replace("version: 1", "version: " + version));
        return new ConfigSource("limited_char_v" + version + ".yaml", changed);
    }

    private <T> T tx(Function<DSLContext, T> work) {
        return runner.inTransaction(work::apply);
    }

    private void run(java.util.function.Consumer<DSLContext> work) {
        runner.inTransaction(dsl -> {
            work.accept(dsl);
            return null;
        });
    }

    private ImportReport importBundle(LoadedConfig config) {
        return tx(dsl -> importer.importConfig(dsl, config, ALICE));
    }

    private void publishTable(VersionRef ref) {
        run(dsl -> versions.approve(dsl, ref, BOB));
        run(dsl -> versions.publish(dsl, ref, BOB, null));
    }

    /** Imports the examples and publishes the tables the banners use, then the aria banner. */
    private void publishAria() {
        importBundle(bundle());
        publishTable(CHAR_V1);
        run(dsl -> banners.approve(dsl, ARIA, BOB));
        run(dsl -> banners.publish(dsl, ARIA, BOB));
    }

    private BannerView view(RegionId region, Instant at) {
        return tx(dsl -> banners.view(dsl, ARIA, region, at)).orElseThrow();
    }

    private VersionState tableState(VersionRef ref) {
        return tx(dsl -> versions.state(dsl, ref));
    }

    private VersionState bannerState() {
        return tx(dsl -> banners.state(dsl, ARIA));
    }

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    // ---------------------------------------------------------------- import

    @Test
    void importStoresDraftsAndIsIdempotent() {
        ImportReport first = importBundle(bundle());

        assertThat(first.created()).contains("item char_aria", "currency spark_limited", "acquisition rules acq_character v2",
                "grant source service:quest-server", "pity pool limited_char", "banner type rerun_character",
                "rate table limited_char v1", "rate table cosmetic_roll v1", "banner limited_aria_2027_01");
        assertThat(tableState(CHAR_V1)).isEqualTo(VersionState.DRAFT);
        assertThat(bannerState()).isEqualTo(VersionState.DRAFT);

        ImportReport second = importBundle(bundle());

        assertThat(second.created()).isEmpty();
        assertThat(second.updated()).isEmpty();
        assertThat(second.unchanged()).hasSize(first.created().size());
    }

    @Test
    void tablesOverTheStateLimitAreRefusedUnlessSimulated() {
        CatalogImport strict = new CatalogImport(clock, 1_000);

        DomainError refused = error(() -> tx(dsl -> strict.importConfig(dsl, bundle(), ALICE)));
        assertThat(refused).isInstanceOf(DomainError.Conflict.class);
        assertThat(refused.message()).contains("rate table limited_char v1 has up to 3600 pity states",
                "since_5 (90)", "long_run_rates: simulated");
        assertThat(error(() -> tableState(CHAR_V1))).as("nothing was imported").isInstanceOf(DomainError.NotFound.class);
    }

    @Test
    void simulatedTableIsPublishedWithASimulatedDisclosure() {
        importBundle(bundle("limited_char.yaml",
                text -> text.replace("  pity_pool: limited_char\n", "  pity_pool: limited_char\n  long_run_rates: simulated\n")));
        publishTable(CHAR_V1);
        run(dsl -> banners.approve(dsl, ARIA, BOB));
        run(dsl -> banners.publish(dsl, ARIA, BOB));

        DisclosureRecord disclosure = tx(dsl -> banners.disclosure(dsl, ARIA, asia, Instant.parse("2027-01-20T00:00:00Z")))
                .orElseThrow();
        assertThat(disclosure.markdown()).contains("**simulated**", " ± ", "Never more than 180 pulls");
        assertThat(disclosure.json()).contains("\"simulation\"");
        DisclosureRecord europe = tx(dsl -> banners.disclosure(dsl, ARIA, this.europe, Instant.parse("2027-01-20T00:00:00Z")))
                .orElseThrow();
        if (europe.rateTable().equals(disclosure.rateTable())) {
            assertThat(europe.json()).as("computed once for the version, the same in every region").isEqualTo(disclosure.json());
        }
    }

    @Test
    void storeProductsAreAppendOnlyVersions() {
        Function<Integer, java.util.function.LongFunction<LoadedConfig>> products = version -> amount -> ConfigLoader.load(
                new ConfigSource("products.yaml", "currencies: { gem: { kind: premium } }\nstore_products: { version: " + version
                        + ", products: { gems: { store_ids: { web: gems }, grants: { gem_paid: " + amount + ", gem_free: 1 } } } }"));

        assertThat(importBundle(products.apply(1).apply(60)).created()).contains("store products v1");
        assertThat(importBundle(products.apply(1).apply(60)).unchanged()).contains("store products v1");
        assertThat(error(() -> importBundle(products.apply(1).apply(70))).message()).contains("give the change a new version");
        assertThat(importBundle(products.apply(2).apply(70)).created()).contains("store products v2");
        assertThat(error(() -> importBundle(products.apply(1).apply(60))).message()).contains("older than v2");
    }

    @Test
    void changedDraftsAreReplacedAndNeedApprovalAgain() {
        importBundle(bundle());
        run(dsl -> versions.approve(dsl, CHAR_V1, BOB));

        ImportReport report = importBundle(bundle("limited_char.yaml", text -> text.replace("hard: 90", "hard: 85")));

        assertThat(report.updated()).containsExactly("rate table limited_char v1");
        assertThat(tableState(CHAR_V1)).isEqualTo(VersionState.DRAFT);
    }

    @Test
    void acquisitionRulesAreVersionedAndGrantSourceChangesAreLogged(DSLContext owner) {
        importBundle(bundle());

        DomainError error = error(() -> importBundle(bundle("acquisition.yaml", text -> text.replace("amount: 40", "amount: 45"))));
        assertThat(error.message()).contains("acquisition rules acq_character v2 already exists with other content; give the change a new version");

        ImportReport report = importBundle(bundle("acquisition.yaml", text -> text
                .replace("amount: 40", "amount: 45")
                .replace("acq_character:\n    version: 2", "acq_character:\n    version: 3")
                .replace("max_per_grant: { premium: 1000 }", "max_per_grant: { premium: 500 }")
                .replace("  service:quest-server:\n    allowed: [exchange_star, \"item:wpn_3*\"]\n"
                        + "    max_per_player_per_day: { exchange_star: 5000 }\n", "")));
        assertThat(report.created()).containsExactly("acquisition rules acq_character v3");
        assertThat(report.updated()).containsExactly("grant source promo_code");
        assertThat(report.deprecated()).containsExactly("grant source service:quest-server");
        assertThat(owner.fetchCount(ACQUISITION_RULES_VERSION, ACQUISITION_RULES_VERSION.RULES_ID.eq("acq_character"))).isEqualTo(2);
        assertThat(owner.fetchValue(ACQUISITION_RULE_GRANT.AMOUNT, ACQUISITION_RULE_GRANT.RULES_ID.eq("acq_character")
                .and(ACQUISITION_RULE_GRANT.VERSION.eq(3)).and(ACQUISITION_RULE_GRANT.SUBJECT.eq("item:char_aria"))
                .and(ACQUISITION_RULE_GRANT.OUTCOME.eq("MAXED_CONVERTED")))).isEqualTo(45L);
        assertThat(owner.fetchValue(GRANT_SOURCE_RULE.MAX_PER_GRANT, GRANT_SOURCE_RULE.SOURCE_ID.eq("promo_code")
                .and(GRANT_SOURCE_RULE.SUBJECT.eq("premium")))).isEqualTo(500L);
        assertThat(owner.select(GRANT_SOURCE_CHANGE.POLICY).from(GRANT_SOURCE_CHANGE)
                .where(GRANT_SOURCE_CHANGE.SOURCE_ID.eq("service:quest-server"))
                .orderBy(GRANT_SOURCE_CHANGE.CHANGE_ID).fetch(GRANT_SOURCE_CHANGE.POLICY))
                .hasSize(2).last().isEqualTo("deprecated");

        DomainError older = error(() -> importBundle(bundle()));
        assertThat(older.message()).contains("acquisition rules acq_character v2 is older than v3, which is already in force");
    }

    @Test
    void itemsAreDeprecatedNotDeletedAndKeepTheirRarity(DSLContext owner) {
        importBundle(bundle());

        ImportReport report = importBundle(bundle("catalog.yaml", text -> text.replace("  wpn_3e: { category: weapon, rarity: 3 }\n", "")
                .replace("pool_weapons_3:         { items: [wpn_3a, wpn_3b, wpn_3c, wpn_3d, wpn_3e] }",
                        "pool_weapons_3:         { items: [wpn_3a, wpn_3b, wpn_3c, wpn_3d] }")));
        assertThat(report.deprecated()).containsExactly("item wpn_3e");
        assertThat(owner.fetchValue(ITEM.DEPRECATED_AT, ITEM.ITEM_ID.eq("wpn_3e"))).isNotNull();

        DomainError error = error(() -> importBundle(bundle("catalog.yaml",
                text -> text.replace("char_m: { category: character, rarity: 4 }", "char_m: { category: character, rarity: 5 }")
                        .replace("pool_standard_4:        { items: [char_x, char_y, char_m, ", "pool_standard_4:        { items: [char_x, char_y, "))));
        assertThat(error.message()).contains("item char_m is character rarity 4; it cannot become character rarity 5");
    }

    @Test
    void pityPoolsCanOnlyGrow() {
        importBundle(bundle());

        DomainError error = error(() -> importBundle(bundle("limited_spark.yaml",
                text -> text.replace("limited_spark: { tags: [limited, character], counters: [] }",
                        "limited_spark: { tags: [limited], counters: [] }")
                        .replace("pity_pool: limited_spark", "pity_pool: limited_spark"))));

        assertThat(error.message()).contains("pity pool limited_spark can only gain tags and counters; it would lose [tag character]");
    }

    // ---------------------------------------------------------------- rate table lifecycle

    @Test
    void theAuthorCannotApprove() {
        importBundle(bundle());

        assertThat(error(() -> run(dsl -> versions.approve(dsl, CHAR_V1, ALICE)))).isInstanceOf(DomainError.Forbidden.class);
        assertThat(error(() -> run(dsl -> versions.publish(dsl, CHAR_V1, BOB, null))).message())
                .contains("is DRAFT; only a APPROVED version can be published");
    }

    @Test
    void publishedVersionsAreFrozen(PostgresFixture fixture) {
        importBundle(bundle());
        publishTable(CHAR_V1);

        assertThat(error(() -> importBundle(bundle("limited_char.yaml", text -> text.replace("hard: 90", "hard: 85")))).message())
                .contains("rate table limited_char v1 is published and frozen");
        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> fixture.dsl().update(RATE_TABLE_VERSION).set(RATE_TABLE_VERSION.SNAPSHOT, "x")
                        .where(RATE_TABLE_VERSION.RATE_TABLE_ID.eq("limited_char")).execute())
                .withMessageContaining("is published and cannot change");
        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> run(dsl -> dsl.deleteFrom(RATE_TABLE_VERSION).where(RATE_TABLE_VERSION.RATE_TABLE_ID.eq("limited_char")).execute()))
                .withMessageContaining("only drafts can be deleted");
    }

    @Test
    void publishedVersionsLoadWithTheSameHash() {
        LoadedConfig config = bundle();
        importBundle(config);
        publishTable(CHAR_V1);

        PublishedTable published = tx(dsl -> versions.published(dsl, CHAR_V1));

        assertThat(published.table().table()).isEqualTo(config.rateTable("limited_char", 1).table());
        assertThat(published.table().rules()).isEqualTo(config.rateTable("limited_char", 1).rules());
        assertThat(published.hash()).isEqualTo(config.rateTable("limited_char", 1).hash());
        assertThat(published.catalog().tags(new org.opengacha.common.id.ItemId("char_aria"))).contains(new Tag("fire"));
    }

    @Test
    void aTamperedSnapshotIsAHardError(PostgresFixture fixture) {
        importBundle(bundle());
        publishTable(CHAR_V1);
        DSLContext owner = fixture.dsl();
        owner.execute("alter table rate_table_version disable trigger rate_table_version_frozen");
        try {
            owner.update(RATE_TABLE_VERSION)
                    .set(RATE_TABLE_VERSION.SNAPSHOT, RATE_TABLE_VERSION.SNAPSHOT.replace("base: 6000", "base: 60000"))
                    .where(RATE_TABLE_VERSION.RATE_TABLE_ID.eq("limited_char"))
                    .execute();
        } finally {
            owner.execute("alter table rate_table_version enable trigger rate_table_version_frozen");
        }

        RateTableVersions fresh = new RateTableVersions(clock);
        assertThatIllegalStateException().isThrownBy(() -> tx(dsl -> fresh.published(dsl, CHAR_V1)))
                .withMessageContaining("Content hash mismatch for rate table limited_char v1");
    }

    @Test
    void unfavourableNewVersionsNeedConfirmation(DSLContext owner) {
        importBundle(bundle("", Function.identity(), charVersion(2, "start: 74", "start: 76")));
        publishTable(CHAR_V1);
        run(dsl -> versions.approve(dsl, CHAR_V2, BOB));

        DomainError refused = error(() -> run(dsl -> versions.publish(dsl, CHAR_V2, BOB, null)));
        assertThat(refused).isInstanceOf(DomainError.Conflict.class);
        assertThat(refused.message()).contains("needs a confirmation", "UNFAVOURABLE tier 5: lower rate on 16 pull(s)");

        PityDiff diff = tx(dsl -> versions.publish(dsl, CHAR_V2, BOB, "soft pity moves for the anniversary rebalance"));
        assertThat(diff.requiresConfirmation()).isTrue();
        assertThat(owner.fetchValue(RATE_TABLE_VERSION.CONFIRMATION, RATE_TABLE_VERSION.VERSION.eq(2)))
                .isEqualTo("soft pity moves for the anniversary rebalance");
    }

    // ---------------------------------------------------------------- banners

    @Test
    void aBannerNeedsPublishedRates() {
        importBundle(bundle());

        DomainError error = error(() -> run(dsl -> banners.approve(dsl, ARIA, BOB)));

        assertThat(error.message()).contains("region asia: rate table limited_char v1 is DRAFT, not published");
    }

    @Test
    void publishingResolvesEveryRegion() {
        publishAria();
        Instant asiaStart = Instant.parse("2027-01-15T02:00:00Z");      // 11:00 in Tokyo
        Instant europeStart = Instant.parse("2027-01-16T10:00:00Z");    // overlay: 11:00 a day later in Berlin

        BannerView asiaView = view(asia, asiaStart);
        assertThat(asiaView.status()).isEqualTo(BannerStatus.LIVE);
        assertThat(asiaView.available()).isTrue();
        assertThat(asiaView.startsAt()).isEqualTo(asiaStart);
        assertThat(asiaView.tags()).containsExactlyInAnyOrder(new Tag("aria"), new Tag("limited"), new Tag("character"));
        assertThat(asiaView.rates().ref()).isEqualTo(CHAR_V1);
        assertThat(view(asia, asiaStart.minusSeconds(1)).status()).isEqualTo(BannerStatus.SCHEDULED);

        assertThat(view(europe, asiaStart).status()).isEqualTo(BannerStatus.SCHEDULED);
        assertThat(view(europe, europeStart).startsAt()).isEqualTo(europeStart);
        assertThat(view(china, asiaStart).status()).isEqualTo(BannerStatus.DISABLED);
        assertThat(view(asia, Instant.parse("2027-02-05T09:00:00Z")).status()).as("17:59 Tokyo has passed").isEqualTo(BannerStatus.ENDED);
    }

    @Test
    void publishedBannersAreFrozen() {
        publishAria();

        assertThat(error(() -> importBundle(bundle("banners.yaml", text -> text.replace("tags: [aria]", "tags: [aria, new]")))).message())
                .contains("banner limited_aria_2027_01 is published and frozen");
    }

    @Test
    void theKillSwitchAndScheduleChangesAreLogged(DSLContext owner) {
        publishAria();
        clock.set(Instant.parse("2027-01-15T12:00:00Z"));   // live in asia, not yet in europe

        run(dsl -> banners.pause(dsl, ARIA, asia, BOB, "wrong rates on display"));
        assertThat(view(asia, clock.instant()).available()).isFalse();
        assertThat(error(() -> run(dsl -> banners.pause(dsl, ARIA, asia, BOB, "again")))).isInstanceOf(DomainError.Conflict.class);
        run(dsl -> banners.resume(dsl, ARIA, asia, BOB, "fixed"));
        assertThat(view(asia, clock.instant()).available()).isTrue();

        Instant later = Instant.parse("2027-01-17T10:00:00Z");
        run(dsl -> banners.reschedule(dsl, ARIA, europe, later, null, BOB, "launch delayed"));
        assertThat(view(europe, clock.instant()).startsAt()).isEqualTo(later);
        assertThat(error(() -> run(dsl -> banners.reschedule(dsl, ARIA, asia, later, null, BOB, "too late"))).message())
                .contains("already started in region");
        assertThat(error(() -> run(dsl -> banners.pause(dsl, ARIA, asia, BOB, " ")))).isInstanceOf(DomainError.Validation.class);

        assertThat(owner.fetch(BANNER_REGION_CHANGE).getValues(BANNER_REGION_CHANGE.CHANGE))
                .containsExactly("paused", "resumed", "start 2027-01-16T10:00:00Z -> 2027-01-17T10:00:00Z");
    }

    @Test
    void ratesCanBeRebound(PostgresFixture fixture) {
        importBundle(bundle("", Function.identity(), charVersion(2, "featured: [char_aria]", "featured: [char_bren]")));
        publishTable(CHAR_V1);
        publishTable(CHAR_V2);
        run(dsl -> banners.approve(dsl, ARIA, BOB));
        run(dsl -> banners.publish(dsl, ARIA, BOB));
        clock.set(Instant.parse("2027-01-20T00:00:00Z"));
        Instant switchAt = clock.instant().plus(Duration.ofHours(1));

        assertThat(error(() -> run(dsl -> banners.rebind(dsl, ARIA, asia, CHAR_V2, switchAt, BOB, BOB, "x", null))))
                .isInstanceOf(DomainError.Forbidden.class);
        assertThat(error(() -> run(dsl -> banners.rebind(dsl, ARIA, asia, CHAR_V2, clock.instant().minusSeconds(1), ALICE, BOB, "x", null))))
                .isInstanceOf(DomainError.Validation.class);

        long binding = tx(dsl -> banners.rebind(dsl, ARIA, asia, CHAR_V2, switchAt, ALICE, BOB, "featured fix", null));

        assertThat(view(asia, switchAt.minusSeconds(1)).rates().ref()).isEqualTo(CHAR_V1);
        assertThat(view(asia, switchAt).rates().ref()).isEqualTo(CHAR_V2);
        assertThat(view(asia, switchAt).bindingId()).isEqualTo(binding);
        assertThat(view(europe, switchAt).rates().ref()).as("other regions keep their binding").isEqualTo(CHAR_V1);

        List<DisclosureRecord> history = tx(dsl -> banners.disclosures(dsl, ARIA, asia));
        assertThat(history).extracting(DisclosureRecord::rateTable).containsExactly(CHAR_V1, CHAR_V2);
        assertThat(history.getFirst().until()).isEqualTo(switchAt);
        assertThat(history.getLast().until()).isNull();
        assertThat(history.getFirst().markdown()).contains("| char_aria |").doesNotContain("char_bren");
        assertThat(history.getLast().markdown()).contains("| char_bren |");
        assertThat(tx(dsl -> banners.disclosure(dsl, ARIA, asia, switchAt.minusSeconds(1))).orElseThrow().until()).isEqualTo(switchAt);

        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> fixture.dsl().deleteFrom(BANNER_RATE_BINDING).execute())
                .withMessageContaining("banner_rate_binding is append-only");
    }

    @Test
    void anUnfavourableRebindNeedsConfirmation() {
        importBundle(bundle("", Function.identity(), charVersion(2, "start: 74", "start: 76")));
        publishTable(CHAR_V1);
        run(dsl -> versions.approve(dsl, CHAR_V2, BOB));
        run(dsl -> versions.publish(dsl, CHAR_V2, BOB, "test"));
        run(dsl -> banners.approve(dsl, ARIA, BOB));
        run(dsl -> banners.publish(dsl, ARIA, BOB));

        assertThat(error(() -> run(dsl -> banners.rebind(dsl, ARIA, asia, CHAR_V2, clock.instant(), ALICE, BOB, "nerf", null))).message())
                .contains("is unfavourable to players and needs a confirmation");
        run(dsl -> banners.rebind(dsl, ARIA, asia, CHAR_V2, clock.instant(), ALICE, BOB, "nerf", "announced on 2027-01-01"));
        assertThat(view(asia, clock.instant()).rates().ref()).isEqualTo(CHAR_V2);
    }
}
