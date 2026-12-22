package org.opengacha.rewards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.opengacha.persistence.jooq.Tables.CAMPAIGN;
import static org.opengacha.persistence.jooq.Tables.MAIL;
import static org.opengacha.persistence.jooq.Tables.REFUND_INCIDENT;
import static org.opengacha.persistence.jooq.Tables.REWARD_DROP;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.account.Accounts;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.config.CampaignDef;
import org.opengacha.config.CampaignDef.Kind;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.VersionedDocument;
import org.opengacha.inventory.Inventory;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.SeededRandom;
import org.opengacha.testing.TestData;
import org.opengacha.wallet.Grant;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Wallet;

/** Mail, notices and drops, down to what lands in the account. */
@PersistenceTest
class RewardSourcesTest {

    private static final Actor ALICE = new Actor("alice");
    private static final Actor BOB = new Actor("bob");
    private static final String QUESTS = "service:quests";
    private static final Instant START = Instant.parse("2027-01-15T00:00:00Z");
    private static final String CONFIG = """
            currencies: { gem: { kind: premium }, star: { kind: standard } }
            grant_sources:
              mail: { allowed: [gem], max_per_grant: { gem: 5000 }, approval_above: { gem: 100 } }
              service:quests: { allowed: [star], max_per_player_per_day: { star: 10 } }
              service:other: { allowed: [star] }
            drop_types:
              version: 1
              types:
                chest: { on_abandon: auto_collect, abandon_after: 10m, player_claim: true, loot: [
                  { weight: 3, rewards: [{ currency: star, amount: 1 }] }, { weight: 1, rewards: [{ currency: star, amount: 2 }] }] }
                boss: { on_abandon: mail, abandon_after: 30m, mail: { title: Left behind } }
                junk: { on_abandon: expire, abandon_after: 1m }
                relic: { on_abandon: persist }
            """;

    private TransactionRunner runner;
    private MutableClock clock;
    private TestData data;
    private Wallet wallet;
    private Grants grants;
    private Campaigns campaigns;
    private Mailbox mailbox;
    private Drops drops;
    private PlayerId player;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        this.clock = clock;
        this.data = data;
        clock.set(START);
        SeededRandom random = new SeededRandom(11);
        wallet = new Wallet(clock, random);
        grants = new Grants(clock, wallet, new Inventory(clock, wallet));
        Accounts accounts = new Accounts(clock, random);
        CatalogDocuments documents = new CatalogDocuments(clock);
        campaigns = new Campaigns(clock, grants);
        mailbox = new Mailbox(clock, random, accounts, campaigns, grants);
        drops = new Drops(runner, clock, random, documents, grants, mailbox);
        player = data.player();
        load(CONFIG);
        runner.inTransaction(dsl -> {
            documents.approve(dsl, VersionedDocument.Kind.DROP_TYPES, 1, BOB);
            documents.publish(dsl, VersionedDocument.Kind.DROP_TYPES, 1, BOB);
            return null;
        });
        clock.set(START.plusSeconds(1)); // campaigns may be for those registered before now
    }

    private void load(String yaml) {
        runner.inTransaction(dsl -> new CatalogImport(clock).importConfig(dsl, ConfigLoader.load(new ConfigSource("t.yaml", yaml)), ALICE));
    }

    private void campaign(String id, String more) {
        load("mail_campaign: { id: " + id + ", title: Sorry, claim_window: { until: \"2027-02-01T00:00:00Z\" }, " + more + " }");
    }

    private void approve(String id) {
        runner.inTransaction(dsl -> {
            campaigns.approve(dsl, Kind.MAIL, id, BOB);
            return null;
        });
    }

    private void publish(String id) {
        approve(id);
        runner.inTransaction(dsl -> {
            campaigns.publish(dsl, Kind.MAIL, id, BOB);
            return null;
        });
    }

    private MailView claim(String id) {
        return runner.inPlayerTransaction(player, tx -> mailbox.claim(tx, id));
    }

    private List<MailView> inbox() {
        return runner.inTransaction(dsl -> mailbox.inbox(dsl, player));
    }

    private long balance(String currency) {
        return runner.inTransaction(dsl -> wallet.balances(dsl, player, Duration.ZERO)).stream()
                .filter(b -> b.currency().equals(new CurrencyId(currency))).mapToLong(b -> b.amount().value()).sum();
    }

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    // ---------------------------------------------------------------- mail

    @Test
    void aCampaignIsClaimedOnceFromTheInbox() {
        campaign("outage", "attachments: [{ currency: gem, amount: 300 }], reason: outage");
        assertThat(inbox()).as("a draft").isEmpty();
        publish("outage");

        assertThat(inbox()).singleElement().satisfies(mail -> {
            assertThat(mail.id()).isEqualTo("outage");
            assertThat(mail.claimedAt()).isNull();
        });
        assertThat(balance("gem")).as("nothing before it is claimed").isZero();
        claim("outage");
        claim("outage");
        assertThat(balance("gem")).as("approved, so above approval_above is fine").isEqualTo(300);
        assertThat(inbox().getFirst().claimedAt()).isNotNull();
        assertThat(runner.inTransaction(dsl -> mailbox.claims(dsl, "outage")).intValue()).isEqualTo(1);
    }

    @Test
    void campaignsNeedTwoPeopleAndAPolicyAndThenFreeze() {
        campaign("big", "attachments: [{ currency: gem, amount: 5001 }]");
        assertThat(error(() -> approve("big")).message()).contains("at most 5000");
        campaign("wrong", "attachments: [{ currency: star, amount: 1 }]");
        assertThat(error(() -> approve("wrong")).message()).contains("may not grant");
        campaign("nowhere", "target: { regions: [atlantis] }");
        assertThat(error(() -> approve("nowhere")).message()).contains("unknown region atlantis");
        campaign("mine", "attachments: [{ currency: gem, amount: 5 }]");
        assertThat(error(() -> runner.inTransaction(dsl -> {
            campaigns.approve(dsl, Kind.MAIL, "mine", ALICE);
            return null;
        }))).isInstanceOf(DomainError.Forbidden.class);

        publish("mine");
        assertThat(error(() -> campaign("mine", "attachments: [{ currency: gem, amount: 6 }]")).message()).contains("give the change a new ID");
        assertThatThrownBy(() -> runner.inTransaction(dsl -> dsl.update(CAMPAIGN).set(CAMPAIGN.CONTENT, "{}").where(CAMPAIGN.CAMPAIGN_ID.eq("mine")).execute()))
                .hasStackTraceContaining("can only be cancelled");
        runner.inTransaction(dsl -> {
            campaigns.cancel(dsl, Kind.MAIL, "mine", ALICE, "typo");
            return null;
        });
        assertThat(inbox()).isEmpty();
        assertThat(error(() -> claim("mine"))).isInstanceOf(DomainError.Conflict.class);
        assertThat(error(() -> campaign("mine", "attachments: [{ currency: gem, amount: 6 }]")).message()).as("cancelled for good").contains("frozen");
    }

    @Test
    void importingCampaignsAloneLeavesTheRestAsItIs() {
        campaign("alone", "attachments: [{ currency: gem, amount: 5 }]");
        publish("alone"); // gem would be deprecated otherwise
        claim("alone");
        assertThat(balance("gem")).isEqualTo(5);
    }

    @Test
    void onlyTheTargetSeesACampaign() {
        campaign("early", "target: { registered_before: \"2027-01-14T00:00:00Z\" }");
        campaign("late", "target: { registered_before: \"2027-01-16T00:00:00Z\" }");
        campaign("staff", "target: { account_classes: [STAFF] }");
        campaign("other", "target: { players: [\"" + data.player().value() + "\"] }");
        campaign("listed", "target: { players: [\"" + player.value() + "\"] }");
        for (String id : List.of("early", "late", "staff", "other", "listed")) {
            publish(id);
        }
        assertThat(inbox()).extracting(MailView::id).containsExactlyInAnyOrder("late", "listed");
        assertThat(error(() -> claim("staff"))).as("as if it did not exist").isInstanceOf(DomainError.NotFound.class);
        clock.set(Instant.parse("2027-02-01T00:00:00Z"));
        assertThat(inbox()).isEmpty();
        assertThat(error(() -> claim("late"))).isInstanceOf(DomainError.Conflict.class);
    }

    private UUID send(String ref, long gems, Instant expires) {
        return runner.inPlayerTransaction(player, tx -> mailbox.send(tx, new MailRequest(
                GrantRequest.of("mail", ref, ALICE, GrantLine.currency("gem", gems)), "Hello", "", expires)));
    }

    @Test
    void mailToOnePlayer() {
        UUID id = send("case-1", 50, START.plus(Duration.ofDays(1)));
        assertThat(send("case-1", 50, null)).as("sent once").isEqualTo(id);
        assertThat(error(() -> send("case-1", 60, null))).isInstanceOf(DomainError.Conflict.class);
        assertThat(error(() -> send("case-2", 101, null)).message()).contains("second person");
        claim(id.toString());
        claim(id.toString());
        assertThat(balance("gem")).isEqualTo(50);
        assertThatThrownBy(() -> runner.inTransaction(dsl -> dsl.update(MAIL).set(MAIL.CLAIMED_AT, (java.time.OffsetDateTime) null).execute()))
                .hasStackTraceContaining("can only be claimed, once");

        UUID late = send("case-3", 50, START.plus(Duration.ofDays(1)));
        PlayerId someone = data.player();
        assertThat(error(() -> runner.inPlayerTransaction(someone, tx -> mailbox.claim(tx, late.toString())))).isInstanceOf(DomainError.NotFound.class);
        clock.set(START.plus(Duration.ofDays(1)));
        assertThat(inbox()).isEmpty();
        assertThat(error(() -> claim(late.toString()))).isInstanceOf(DomainError.Conflict.class);
    }

    @Test
    void expiringCurrencyIsAnnouncedOnce() {
        runner.inPlayerTransaction(player, tx -> wallet.grant(tx, Grant.free(new CurrencyId("gem"), 40, SourceType.EVENT, new SourceRef("x"))
                .expiringAt(START.plus(Duration.ofDays(5)))));
        MailNotices notices = new MailNotices(runner, clock, mailbox);
        CampaignDef.Mail text = new CampaignDef.Mail("{amount} {currency} expire", "on {date}");
        assertThat(notices.currencyExpiring(Duration.ofDays(3), text, 10)).isZero();
        clock.set(START.plus(Duration.ofDays(3)));
        assertThat(notices.currencyExpiring(Duration.ofDays(3), text, 10)).isEqualTo(1);
        assertThat(notices.currencyExpiring(Duration.ofDays(3), text, 10)).isZero();
        assertThat(notices.graceEnding(text, 10)).isZero();
        assertThat(inbox()).singleElement().satisfies(mail -> {
            assertThat(mail.title()).isEqualTo("40 gem expire");
            assertThat(mail.body()).isEqualTo("on 2027-01-20");
            assertThat(claim(mail.id()).claimedAt()).as("dismissed").isNotNull();
        });
    }

    @Test
    void theEndOfAGracePeriodIsAnnouncedOnceItIsNear() {
        MailNotices notices = new MailNotices(runner, clock, mailbox);
        CampaignDef.Mail text = new CampaignDef.Mail("Cover your debt", "before {date}");
        runner.inTransaction(dsl -> dsl.insertInto(REFUND_INCIDENT)
                .set(REFUND_INCIDENT.PLAYER_ID, player.value()).set(REFUND_INCIDENT.REGION_ID, (short) player.region().value())
                .set(REFUND_INCIDENT.OPENED_AT, START.atOffset(ZoneOffset.UTC)).set(REFUND_INCIDENT.DURING_DEBT, false)
                .set(REFUND_INCIDENT.GRACE_STATE, "RUNNING").set(REFUND_INCIDENT.GRACE_ENDS_AT, START.plus(Duration.ofDays(7)).atOffset(ZoneOffset.UTC))
                .execute());
        assertThat(notices.graceEnding(text, 10)).as("the refund policy has not warned yet").isZero();
        runner.inTransaction(dsl -> dsl.update(REFUND_INCIDENT).set(REFUND_INCIDENT.GRACE_WARNED_AT, START.atOffset(ZoneOffset.UTC)).execute());
        assertThat(notices.graceEnding(text, 10)).isEqualTo(1);
        assertThat(notices.graceEnding(text, 10)).isZero();
        assertThat(inbox()).singleElement().satisfies(mail -> assertThat(mail.body()).isEqualTo("before 2027-01-22"));
    }

    // ---------------------------------------------------------------- drops

    private DropView open(String ref, String type, GrantLine... lines) {
        return runner.inPlayerTransaction(player, tx -> drops.open(tx, QUESTS, new SourceRef(ref), type, List.of(lines), new Actor(QUESTS)));
    }

    private int sweep() {
        return drops.sweep(100, (id, failure) -> {
            throw failure;
        });
    }

    @Test
    void aChestIsRolledWhenItOpens() {
        DropView first = open("chest-1", "chest");
        assertThat(open("chest-1", "chest")).as("no second roll").isEqualTo(first);
        assertThat(balance("star")).isZero();
        runner.inPlayerTransaction(player, tx -> drops.claimByPlayer(tx, first.id()));
        DropView again = runner.inPlayerTransaction(player, tx -> drops.claim(tx, first.id(), QUESTS));
        assertThat(again.state()).isEqualTo(DropView.State.CLAIMED);
        assertThat(balance("star")).isEqualTo(((GrantLine.Currency) first.contents().getFirst()).amount());
        assertThat(open("chest-1", "chest").state()).as("not a fresh one").isEqualTo(DropView.State.CLAIMED);

        List<Long> amounts = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            amounts.add(((GrantLine.Currency) open("many-" + i, "chest").contents().getFirst()).amount());
        }
        assertThat(amounts.stream().filter(a -> a == 1).count()).as("about 150 of 200").isBetween(125L, 175L);
    }

    @Test
    void whatIsLeftBehindFollowsItsType() {
        DropView chest = open("a", "chest");
        DropView boss = open("b", "boss", GrantLine.currency("star", 3));
        DropView junk = open("c", "junk", GrantLine.currency("star", 1));
        DropView relic = open("d", "relic", GrantLine.currency("star", 1));
        assertThat(sweep()).as("too early").isZero();
        clock.set(START.plus(Duration.ofHours(1)));
        assertThat(sweep()).isEqualTo(3);
        assertThat(sweep()).isZero();

        List<DropView> all = runner.inTransaction(dsl -> drops.history(dsl, player, 10));
        assertThat(all).extracting(DropView::id, DropView::state).containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple(chest.id(), DropView.State.CLAIMED), org.assertj.core.groups.Tuple.tuple(boss.id(), DropView.State.MAILED),
                org.assertj.core.groups.Tuple.tuple(junk.id(), DropView.State.EXPIRED), org.assertj.core.groups.Tuple.tuple(relic.id(), DropView.State.OPEN));
        long before = balance("star");
        assertThat(inbox()).singleElement().satisfies(mail -> assertThat(mail.title()).isEqualTo("Left behind"));
        claim(inbox().getFirst().id());
        assertThat(balance("star")).isEqualTo(before + 3);
        assertThatThrownBy(() -> runner.inTransaction(dsl -> dsl.update(REWARD_DROP).set(REWARD_DROP.CONTENTS, "[]").execute()))
                .hasStackTraceContaining("is final");
    }

    @Test
    void loggingInRecoversWhatACrashLeft() {
        open("a", "chest");
        open("b", "boss", GrantLine.currency("star", 3));
        DropView junk = open("c", "junk", GrantLine.currency("star", 1));
        assertThat(runner.inPlayerTransaction(player, drops::recover).intValue()).isEqualTo(2);
        assertThat(balance("star")).isPositive();
        assertThat(inbox()).hasSize(1);
        List<DropView> left = runner.inTransaction(dsl -> drops.open(dsl, player));
        assertThat(left).as("still there to go back for").extracting(DropView::id).containsExactly(junk.id());
    }

    @Test
    void refusedDrops() {
        assertThat(error(() -> open("a", "nope"))).isInstanceOf(DomainError.NotFound.class);
        assertThat(error(() -> open("a", "boss"))).as("nothing inside").isInstanceOf(DomainError.Validation.class);
        assertThat(error(() -> open("a", "chest", GrantLine.currency("star", 1)))).isInstanceOf(DomainError.Validation.class);
        assertThat(error(() -> open("a", "boss", GrantLine.currency("gem", 1)))).as("not this service's to give").isInstanceOf(DomainError.Forbidden.class);
        DropView boss = open("a", "boss", GrantLine.currency("star", 1));
        assertThat(error(() -> runner.inPlayerTransaction(player, tx -> drops.claimByPlayer(tx, boss.id())))).isInstanceOf(DomainError.Forbidden.class);
        assertThat(error(() -> runner.inPlayerTransaction(player, tx -> drops.claim(tx, boss.id(), "service:other")))).isInstanceOf(DomainError.NotFound.class);
    }

    @Test
    void aDropOverTheDailyLimitIsTriedAgainLater() {
        runner.inPlayerTransaction(player, tx -> grants.grant(tx, GrantRequest.of(QUESTS, "x", new Actor(QUESTS), GrantLine.currency("star", 10))));
        DropView chest = open("a", "chest");
        clock.set(START.plus(Duration.ofMinutes(11)));
        List<UUID> failed = new ArrayList<>();
        assertThat(drops.sweep(10, (id, failure) -> failed.add(id))).isEqualTo(1);
        assertThat(failed).containsExactly(chest.id());
        assertThat(drops.sweep(10, (id, failure) -> failed.add(id))).as("not at once").isZero();
        clock.set(START.plus(Duration.ofDays(2)));
        assertThat(sweep()).isEqualTo(1);
        assertThat(balance("star")).isGreaterThan(10);
    }
}
