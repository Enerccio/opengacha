package org.opengacha.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.account.Accounts;
import org.opengacha.audit.Event;
import org.opengacha.audit.EventLog;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.catalog.RateTableVersions;
import org.opengacha.catalog.ShopVersions;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.VersionRef;
import org.opengacha.engine.event.Funding;
import org.opengacha.gacha.Gacha;
import org.opengacha.inventory.Inventory;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.rewards.Campaigns;
import org.opengacha.rewards.GrantLine;
import org.opengacha.rewards.Grants;
import org.opengacha.rewards.Mailbox;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.SeededRandom;
import org.opengacha.testing.TestData;
import org.opengacha.wallet.Grant;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Wallet;
import org.opengacha.wallet.WalletJobs;

/** Admin grants, the rate monitor, and the end of a banner's currency. */
@PersistenceTest
class OperationsTest {

    private static final Actor ALICE = new Actor("alice");
    private static final Actor BOB = new Actor("bob");
    private static final Actor SAM = new Actor("sam");
    private static final Instant START = Instant.parse("2027-01-15T00:00:00Z");
    private static final RoleLimits SUPPORT = new RoleLimits(Map.of("gem", 100L));
    private static final String CONFIG = """
            currencies:
              gem: { kind: premium }
              star: { kind: standard }
              point: { kind: token, scope: { type: banner, banner: fest }, on_scope_end: { action: convert, to: star, ratio: "1:2" } }
            grant_sources:
              admin_grant: { allowed: [gem, star], requires: [reason], max_per_grant: { gem: 5000 }, approval_above: { gem: 1000 } }
              mail: { allowed: [gem] }
            categories: { unit: { acquisition: { ref: acq } } }
            items: { rare: { category: unit, rarity: 5 }, common: { category: unit, rarity: 3 } }
            pools: { p5: { items: [rare] }, p3: { items: [common] } }
            pity_pools: { pity: { counters: [since_5] } }
            acquisition_rules: { acq: { version: 1, by_rarity: { 5: {}, 3: {} } } }
            banner_types: { kind: { pity_pool: pity, cost: [{ currency: gem, amount: 1 }] } }
            ---
            rate_table:
              id: table
              version: 1
              pity_pool: pity
              weight_scale: 1_000_000
              tiers:
                - { rarity: 5, base: 100_000, pity: { counter: since_5, hard: 10 }, resets: [since_5] }
                - { rarity: 3, base: remainder }
              distribution:
                5: { strategy: uniform, pool: { ref: p5 } }
                3: { strategy: uniform, pool: { ref: p3 } }
            ---
            banner:
              id: fest
              base:
                banner_type: kind
                rate_table: { id: table, version: 1 }
                schedule: { start: "2027-01-01T00:00:00Z", end: "2027-02-01T00:00:00Z" }
            """;

    private TransactionRunner runner;
    private MutableClock clock;
    private TestData data;
    private Wallet wallet;
    private Gacha gacha;
    private RateTableVersions versions;
    private AdminGrants admin;
    private Banners banners;
    private RateChanges changes;
    private PlayerId player;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        this.clock = clock;
        this.data = data;
        clock.set(START);
        SeededRandom random = new SeededRandom(5);
        wallet = new Wallet(clock, random);
        Inventory inventory = new Inventory(clock, wallet);
        Grants grants = new Grants(clock, wallet, inventory);
        Accounts accounts = new Accounts(clock, random);
        versions = new RateTableVersions(clock);
        banners = new Banners(clock, versions, List.of(Funding.of("gem_paid", 1)));
        gacha = new Gacha(clock, new SeededRandom(2027), random, banners, wallet, inventory,
                new PlayerPolicies(clock, accounts, new CatalogDocuments(clock), new ShopVersions(clock)));
        admin = new AdminGrants(runner, clock, random, grants, new Mailbox(clock, random, accounts, new Campaigns(clock, grants), grants));
        changes = new RateChanges(clock, random, banners);
        player = data.player();
        runner.inTransaction(dsl -> new CatalogImport(clock).importConfig(dsl, ConfigLoader.load(new ConfigSource("t.yaml", CONFIG)), ALICE));
        runner.inTransaction(dsl -> {
            VersionRef table = new VersionRef("table", 1);
            versions.approve(dsl, table, BOB);
            versions.reject(dsl, table, ALICE);
            versions.approve(dsl, table, BOB);
            versions.publish(dsl, table, BOB, null);
            banners.approve(dsl, new BannerId("fest"), BOB);
            banners.publish(dsl, new BannerId("fest"), BOB);
            return null;
        });
    }

    private static AdminGrants.Request gems(long amount) {
        return new AdminGrants.Request(List.of(GrantLine.currency("gem", amount)), "lost items", null);
    }

    private void grant(PlayerId to, String ref, long amount) {
        runner.inPlayerTransaction(to, tx -> admin.grant(tx, ref, gems(amount), SAM, SUPPORT));
    }

    private void give(String currency, long amount) {
        runner.inPlayerTransaction(player, tx -> wallet.grant(tx, Grant.free(new CurrencyId(currency), amount, SourceType.EVENT, new SourceRef("x"))));
    }

    private long balance(String currency) {
        return runner.inTransaction(dsl -> wallet.spendable(dsl, player, new CurrencyId(currency))).value();
    }

    private List<Event> events(String type) {
        return runner.inTransaction(dsl -> new EventLog().find(dsl, new EventLog.Filter(null, type, null, false, null), 500));
    }

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    @Test
    void aRoleGivesOnlySoMuchADay() {
        grant(player, "a", 60);
        grant(player, "a", 60); // the same request again
        assertThat(balance("gem")).isEqualTo(60);
        PlayerId other = data.player();
        assertThat(error(() -> grant(other, "b", 50))).as("over all players").isInstanceOf(DomainError.Forbidden.class)
                .extracting(DomainError::message).asString().contains("you gave 60 already");
        AdminGrants.Text text = new AdminGrants.Text("Sorry", "", null);
        runner.inPlayerTransaction(other, tx -> admin.mail(tx, "m", gems(40), text, SAM, SUPPORT));
        assertThat(error(() -> grant(other, "c", 1)).message()).as("mail counts when it is sent").contains("you gave 100 already");
        assertThat(error(() -> runner.inPlayerTransaction(player, tx -> admin.grant(tx, "d",
                new AdminGrants.Request(List.of(GrantLine.currency("star", 1)), "x", null), SAM, SUPPORT))).message()).as("not listed").contains("may not give this");
        clock.set(START.plus(Duration.ofHours(25)));
        grant(player, "e", 100);
        assertThat(balance("gem")).isEqualTo(160);
        assertThat(events("grant_made")).allMatch(Event::audit).hasSize(2);
    }

    @Test
    void moreNeedsASecondPerson() {
        assertThat(error(() -> runner.inPlayerTransaction(player, tx -> admin.grant(tx, "a", gems(1001), ALICE, RoleLimits.NONE))).message())
                .contains("second person");
        Proposal proposal = runner.inPlayerTransaction(player, tx -> admin.propose(tx, gems(1001), null, SAM));
        assertThat(balance("gem")).isZero();
        assertThat(error(() -> admin.approve(proposal.id(), SAM))).isInstanceOf(DomainError.Forbidden.class);
        Proposal approved = admin.approve(proposal.id(), ALICE);
        assertThat(approved.state()).isEqualTo(Proposal.State.APPROVED);
        assertThat(balance("gem")).isEqualTo(1001);
        assertThat(error(() -> admin.approve(proposal.id(), BOB)).message()).contains("already approved by alice");
        grant(player, "b", 100); // what a second person approved does not use up the limit
        List<Proposal> open = runner.inTransaction(admin::open);
        assertThat(open).isEmpty();

        assertThat(error(() -> runner.inPlayerTransaction(player, tx -> admin.propose(tx, gems(5001), null, SAM))).message())
                .as("never allowed, so refused at once").contains("at most 5000");
        assertThat(error(() -> admin.approve(UUID.randomUUID(), ALICE))).isInstanceOf(DomainError.NotFound.class);
    }

    @Test
    void proposedMailIsSentOnApprovalOrNotAtAll() {
        AdminGrants.Text text = new AdminGrants.Text("Sorry", "", START.plus(Duration.ofDays(1)));
        Proposal mail = runner.inPlayerTransaction(player, tx -> admin.propose(tx, gems(2000), text, SAM));
        runner.inTransaction(dsl -> admin.reject(dsl, mail.id(), SAM, " wrong player "));
        assertThat(events("mail_sent")).isEmpty();
        Proposal late = runner.inPlayerTransaction(player, tx -> admin.propose(tx, gems(2000), text, SAM));
        Proposal good = runner.inPlayerTransaction(player, tx -> admin.propose(tx, gems(2000), text, SAM));
        admin.approve(good.id(), BOB);
        assertThat(events("mail_sent")).singleElement().satisfies(event -> assertThat(event.actor()).isEqualTo("sam"));
        clock.set(START.plus(Duration.ofDays(2)));
        assertThat(error(() -> admin.approve(late.id(), BOB)).message()).contains("in the past");
        List<Proposal> open = runner.inTransaction(admin::open);
        assertThat(open).as("still open").extracting(Proposal::id).containsExactly(late.id());
        Map<String, Integer> overdue = runner.inTransaction(dsl -> new Backlog().overdue(dsl, clock.instant()));
        assertThat(overdue).containsEntry("grant_proposals", 1).containsEntry("expired_lots", 0).containsEntry("refunds", 0);
        List<Proposal> all = runner.inTransaction(dsl -> admin.all(dsl, 10));
        assertThat(all).extracting(Proposal::decisionReason).contains("wrong player");
    }

    @Test
    void pullsAreComparedWithTheOddsTheyHad() {
        give("gem", 400);
        for (int i = 0; i < 40; i++) {
            runner.inPlayerTransaction(player, tx -> gacha.pull(tx, new BannerId("fest"), 10));
        }
        assertThat(events("pulls_made")).hasSize(40);
        List<RateMonitor.Line> lines = runner.inTransaction(dsl -> new RateMonitor(versions).check(dsl, START));
        assertThat(lines).extracting(RateMonitor.Line::rarity).containsExactly(5, 3);
        RateMonitor.Line rare = lines.getFirst();
        assertThat(rare.pulls()).isEqualTo(400);
        assertThat(rare.expected()).as("more than 10 %, since pity is part of it").isBetween(50.0, 75.0);
        assertThat(rare.deviation()).isNotZero().isBetween(-4.0, 4.0);
        assertThat(lines.getLast().hits() + rare.hits()).isEqualTo(400);

        List<RateMonitor.Line> none = runner.inTransaction(dsl -> new RateMonitor(versions).check(dsl, START.plusSeconds(1)));
        assertThat(none).isEmpty();
    }

    @Test
    void aPublishedBannerGetsOtherRatesFromASecondPerson() {
        BannerId fest = new BannerId("fest");
        String table = CONFIG.substring(CONFIG.indexOf("rate_table:"), CONFIG.indexOf("---\nbanner:"));
        String worse = CONFIG + "---\n" + table.replace("version: 1", "version: 2").replace("base: 100_000", "base: 50_000");
        runner.inTransaction(dsl -> new CatalogImport(clock).importConfig(dsl, ConfigLoader.load(new ConfigSource("t.yaml", worse)), ALICE));
        VersionRef v2 = new VersionRef("table", 2);
        assertThat(error(() -> runner.inTransaction(dsl -> changes.propose(dsl, fest, player.region(), v2, null, "nerf", ALICE))).message())
                .as("not published").contains("table v2");
        runner.inTransaction(dsl -> {
            versions.approve(dsl, v2, BOB);
            versions.publish(dsl, v2, BOB, "announced");
            return null;
        });
        assertThat(error(() -> runner.inTransaction(dsl -> changes.propose(dsl, fest, player.region(), v2, START.minusSeconds(1), "nerf", ALICE))))
                .isInstanceOf(DomainError.Validation.class);
        RateChange proposed = runner.inTransaction(dsl -> changes.propose(dsl, fest, player.region(), v2, null, "nerf", ALICE));
        assertThat(proposed.unfavourable()).isNotEmpty();
        assertThat(error(() -> runner.inTransaction(dsl -> changes.approve(dsl, proposed.id(), ALICE, "ok")))).isInstanceOf(DomainError.Forbidden.class);
        assertThat(error(() -> runner.inTransaction(dsl -> changes.approve(dsl, proposed.id(), BOB, null))).message()).contains("needs a confirmation");
        List<RateChange> open = runner.inTransaction(changes::open);
        assertThat(open).as("still open").extracting(RateChange::id).containsExactly(proposed.id());

        clock.set(START.plusSeconds(60));
        RateChange approved = runner.inTransaction(dsl -> changes.approve(dsl, proposed.id(), BOB, "announced"));
        assertThat(approved.state()).isEqualTo(Proposal.State.APPROVED);
        VersionRef bound = runner.inTransaction(dsl -> banners.view(dsl, fest, player.region(), clock.instant()).orElseThrow().rates().ref());
        assertThat(bound).isEqualTo(v2);
        assertThat(events("rate_change_changed")).hasSize(2).allMatch(Event::audit);

        VersionRef v1 = new VersionRef("table", 1);
        RateChange back = runner.inTransaction(dsl -> changes.propose(dsl, fest, player.region(), v1, null, "sorry", ALICE));
        assertThat(back.unfavourable()).isEmpty();
        runner.inTransaction(dsl -> changes.reject(dsl, back.id(), ALICE, "not yet"));
        assertThat(error(() -> runner.inTransaction(dsl -> changes.approve(dsl, back.id(), BOB, null))).message()).contains("already rejected by alice");
    }

    @Test
    void aBannersCurrencyEndsWithIt() {
        give("point", 5);
        WalletJobs jobs = new WalletJobs(wallet, runner, clock);
        assertThat(jobs.endBannerScopes()).isEmpty();
        clock.set(Instant.parse("2027-02-01T00:00:00Z"));
        assertThat(jobs.endBannerScopes()).singleElement().satisfies(report -> assertThat(report.players()).isEqualTo(1));
        assertThat(balance("point")).isZero();
        assertThat(balance("star")).isEqualTo(10);
        assertThat(jobs.endBannerScopes()).as("done").isEmpty();
        assertThat(events("currency_scope_ended")).singleElement().satisfies(event -> assertThat(event.audit()).isTrue());
    }

    @Test
    void theCatalogsHistoryIsRecorded() {
        assertThat(events("catalog_imported")).singleElement().satisfies(event -> assertThat(event.data()).contains("rate table table v1"));
        assertThat(events("catalog_changed")).extracting(Event::data).filteredOn(data -> data.contains("rate_table"))
                .containsExactly("{\"kind\":\"rate_table\",\"state\":\"published\"}", "{\"kind\":\"rate_table\",\"state\":\"approved\"}",
                        "{\"kind\":\"rate_table\",\"state\":\"draft\"}", "{\"kind\":\"rate_table\",\"state\":\"approved\"}");
    }
}
