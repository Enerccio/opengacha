package org.opengacha.rewards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.opengacha.persistence.jooq.Tables.CURRENCY_LOT;
import static org.opengacha.persistence.jooq.Tables.GRANT_RECORD;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.inventory.AcquisitionOutcome;
import org.opengacha.inventory.Inventory;
import org.opengacha.inventory.ItemAcquired;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.SeededRandom;
import org.opengacha.testing.TestData;
import org.opengacha.testing.TestData.SourceRule;
import org.opengacha.wallet.LedgerReason;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Wallet;

@PersistenceTest
class GrantsTest {

    private static final Actor OPS = new Actor("ops-1");
    private static final Actor LEAD = new Actor("lead-2");
    private static final Actor QUESTS = new Actor("service:quest-server");

    private TransactionRunner runner;
    private MutableClock clock;
    private TestData data;
    private Wallet wallet;
    private Inventory inventory;
    private Grants grants;
    private PlayerId player;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        this.clock = clock;
        this.data = data;
        wallet = new Wallet(clock, new SeededRandom(5));
        inventory = new Inventory(clock, wallet);
        grants = new Grants(clock, wallet, inventory);
        player = data.player();
        data.currency("premium", "PREMIUM");
        data.currency("star", "STANDARD");
        data.category("character", "acq_character");
        data.category("material", "acq_material");
        data.item("hero", "character", 5);
        data.item("mat_ore", "material", 1);
        data.item("mat_wood", "material", 1);
        data.acquisitionRules("acq_character", 1);
        data.acquisitionRule("acq_character", 1, "rarity:5", 2, Map.of("star", 10L), Map.of("star", 25L));
        data.acquisitionRules("acq_material", 1);
        data.acquisitionRule("acq_material", 1, "rarity:1", null, Map.of(), Map.of());
        data.grantSource("mail", List.of(),
                SourceRule.allow("premium"), SourceRule.allow("star"), SourceRule.allow("item:*"));
        data.grantSource("admin_grant", List.of("reason", "ticket_ref"),
                new SourceRule("premium", 5_000L, null, 1_000L), SourceRule.allow("item:*"));
        data.grantSource("service:quest-server", List.of(),
                new SourceRule("star", null, 100L, null), new SourceRule("item:mat_*", null, 3L, null));
    }

    private GrantOutcome grant(GrantRequest request) {
        return runner.inPlayerTransaction(player, tx -> grants.grant(tx, request));
    }

    private DomainError refused(GrantRequest request) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(() -> grant(request)).actual().error();
    }

    private long balance(String currency) {
        return runner.inTransaction(dsl -> wallet.balances(dsl, player, Duration.ZERO)).stream()
                .filter(b -> b.currency().equals(new CurrencyId(currency))).mapToLong(b -> b.amount().value()).sum();
    }

    @Test
    void aGrantGivesCurrencyAndItemsThroughTheUsualPaths() {
        GrantOutcome outcome = grant(GrantRequest.of("mail", "mail-2027-01-maintenance", OPS,
                GrantLine.currency("premium", 300), GrantLine.item("hero", 3), GrantLine.currency("premium", 200)));

        assertThat(outcome.replayed()).isFalse();
        assertThat(outcome.currencies()).singleElement().satisfies(result -> {
            assertThat(result.granted().value()).isEqualTo(500);
            assertThat(result.entries().getFirst().sourceType()).isEqualTo(SourceType.MAIL);
            assertThat(result.entries().getFirst().sourceRef().value()).isEqualTo("grant:" + outcome.grantId());
            assertThat(result.entries().getFirst().reason()).isEqualTo(LedgerReason.GRANT);
        });
        // copies go through acquisition: new, duplicate, then converted at max_copies 2
        assertThat(outcome.items()).extracting(ItemAcquired::outcome).containsExactly(
                AcquisitionOutcome.NEW, AcquisitionOutcome.DUPLICATE, AcquisitionOutcome.MAXED_CONVERTED);
        assertThat(balance("premium")).isEqualTo(500);
        assertThat(balance("star")).isEqualTo(10 + 25);
        // a source never mints paid currency
        List<String> kinds = runner.inTransaction(dsl -> dsl.selectDistinct(CURRENCY_LOT.KIND).from(CURRENCY_LOT).fetch(CURRENCY_LOT.KIND));
        assertThat(kinds).containsExactly("FREE");
    }

    @Test
    void grantsAreIdempotentPerPlayerSourceAndReference() {
        GrantRequest request = GrantRequest.of("mail", "mail-1", OPS, GrantLine.currency("star", 50));
        GrantOutcome first = grant(request);

        GrantOutcome again = grant(request);

        assertThat(again.replayed()).isTrue();
        assertThat(again.grantId()).isEqualTo(first.grantId());
        assertThat(balance("star")).isEqualTo(50);
        assertThat(refused(GrantRequest.of("mail", "mail-1", OPS, GrantLine.currency("star", 60))))
                .isEqualTo(new DomainError.Conflict("Grant mail mail-1 was already made with other contents"));
        // another player can get the same mail
        PlayerId other = data.player();
        runner.inPlayerTransaction(other, tx -> grants.grant(tx, request));
        int records = runner.inTransaction(dsl -> dsl.fetchCount(GRANT_RECORD));
        assertThat(records).isEqualTo(2);
    }

    @Test
    void onlyWhatThePolicyAllows() {
        assertThat(refused(GrantRequest.of("service:quest-server", "q-1", QUESTS, GrantLine.currency("premium", 1))))
                .isEqualTo(new DomainError.Forbidden("Grant source service:quest-server may not grant currency premium"));
        assertThat(refused(GrantRequest.of("service:quest-server", "q-1", QUESTS, GrantLine.item("hero", 1))))
                .isEqualTo(new DomainError.Forbidden("Grant source service:quest-server may not grant item hero"));
        assertThat(refused(GrantRequest.of("promo_code", "code-1", OPS, GrantLine.currency("star", 1))))
                .isEqualTo(new DomainError.NotFound("grant source", "promo_code"));
        assertThat(refused(GrantRequest.of("mail", "empty", OPS)))
                .isEqualTo(new DomainError.Validation("lines", "A grant must give something"));
        GrantOutcome ore = grant(GrantRequest.of("service:quest-server", "q-2", QUESTS, GrantLine.item("mat_ore", 2)));
        assertThat(ore.items()).hasSize(2);
    }

    @Test
    void requiredFieldsLimitsAndApproval() {
        GrantRequest gems = GrantRequest.of("admin_grant", "case-1", OPS, GrantLine.currency("premium", 800));
        assertThat(refused(gems)).isEqualTo(new DomainError.Validation("reason", "Required by grant source admin_grant"));
        assertThat(refused(gems.because("lost purchase", "  "))).isEqualTo(
                new DomainError.Validation("ticket_ref", "Required by grant source admin_grant"));
        grant(gems.because("lost purchase", "T-17"));

        GrantRequest big = GrantRequest.of("admin_grant", "case-2", OPS, GrantLine.currency("premium", 3000)).because("outage", "T-18");
        assertThat(refused(big)).isEqualTo(new DomainError.Forbidden(
                "Granting more than 1000 of premium from admin_grant needs a second person's approval"));
        assertThat(refused(big.approvedBy(OPS))).isEqualTo(new DomainError.Forbidden(
                "A grant cannot be approved by the person who makes it"));
        grant(big.approvedBy(LEAD));

        GrantRequest huge = GrantRequest.of("admin_grant", "case-3", OPS,
                GrantLine.currency("premium", 3000), GrantLine.currency("premium", 2500)).because("outage", "T-19").approvedBy(LEAD);
        assertThat(refused(huge)).isEqualTo(new DomainError.Forbidden(
                "Grant source admin_grant grants at most 5000 of premium at a time; this grant has 5500"));
        assertThat(balance("premium")).isEqualTo(3800);
        String approver = runner.inTransaction(dsl -> dsl.select(GRANT_RECORD.APPROVED_BY).from(GRANT_RECORD)
                .where(GRANT_RECORD.SOURCE_REF.eq("case-2")).fetchSingle().value1());
        assertThat(approver).isEqualTo("lead-2");
    }

    @Test
    void dailyLimitsCountTheLast24Hours() {
        grant(GrantRequest.of("service:quest-server", "q-1", QUESTS, GrantLine.currency("star", 60), GrantLine.item("mat_ore", 2)));
        clock.advance(Duration.ofHours(20));
        grant(GrantRequest.of("service:quest-server", "q-2", QUESTS, GrantLine.currency("star", 40)));

        assertThat(refused(GrantRequest.of("service:quest-server", "q-3", QUESTS, GrantLine.currency("star", 1))))
                .isEqualTo(new DomainError.Forbidden(
                        "Grant source service:quest-server grants at most 100 of star per player in 24 hours; 100 already granted"));
        // the item limit counts every item matching mat_*
        assertThat(refused(GrantRequest.of("service:quest-server", "q-4", QUESTS, GrantLine.item("mat_wood", 2))))
                .isEqualTo(new DomainError.Forbidden(
                        "Grant source service:quest-server grants at most 3 of item:mat_* per player in 24 hours; 2 already granted"));

        clock.advance(Duration.ofHours(5)); // the first grant is now more than 24 hours old
        grant(GrantRequest.of("service:quest-server", "q-3", QUESTS, GrantLine.currency("star", 60)));
        assertThat(balance("star")).isEqualTo(160);
    }

    @Test
    void parallelGrantsApplyOnceAndRespectDailyLimits() throws Exception {
        java.util.concurrent.atomic.AtomicInteger applied = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger refused = new java.util.concurrent.atomic.AtomicInteger();
        List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 10; i++) {
                // the same mail, delivered ten times at once
                futures.add(pool.submit(() -> {
                    if (!grant(GrantRequest.of("mail", "mail-1", OPS, GrantLine.currency("premium", 100))).replayed()) {
                        applied.incrementAndGet();
                    }
                }));
                // ten different quest rewards of 30 against a daily limit of 100
                String ref = "q-" + i;
                futures.add(pool.submit(() -> {
                    try {
                        grant(GrantRequest.of("service:quest-server", ref, QUESTS, GrantLine.currency("star", 30)));
                    } catch (DomainException e) {
                        assertThat(e.error()).isInstanceOf(DomainError.Forbidden.class);
                        refused.incrementAndGet();
                    }
                }));
            }
            for (var future : futures) {
                future.get();
            }
        }

        assertThat(applied.get()).isEqualTo(1);
        assertThat(balance("premium")).isEqualTo(100);
        assertThat(balance("star")).isEqualTo(90);
        assertThat(refused.get()).isEqualTo(7);
    }

    @Test
    void theGrantLogIsAppendOnly() {
        grant(GrantRequest.of("mail", "mail-1", OPS, GrantLine.currency("star", 5)));

        assertThatExceptionOfType(DataAccessException.class).isThrownBy(() -> runner.inTransaction(dsl ->
                dsl.update(GRANT_RECORD).set(GRANT_RECORD.ACTOR, "someone-else").execute()));
    }
}
