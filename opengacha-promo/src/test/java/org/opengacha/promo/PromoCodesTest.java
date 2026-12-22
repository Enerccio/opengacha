package org.opengacha.promo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.opengacha.persistence.jooq.Tables.PROMO_CODE;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.account.Accounts;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.config.CampaignDef.Kind;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.inventory.Inventory;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.rewards.Campaigns;
import org.opengacha.rewards.Grants;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.SeededRandom;
import org.opengacha.testing.TestData;
import org.opengacha.wallet.Wallet;

@PersistenceTest
class PromoCodesTest {

    private static final Actor ALICE = new Actor("alice");
    private static final Actor BOB = new Actor("bob");
    private static final String KEY = "a-key-for-tests-with-32-characters";

    private TransactionRunner runner;
    private MutableClock clock;
    private TestData data;
    private Wallet wallet;
    private Campaigns campaigns;
    private Accounts accounts;
    private Grants grants;
    private PromoCodes codes;
    private PlayerId player;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        this.clock = clock;
        this.data = data;
        clock.set(Instant.parse("2027-01-15T00:00:00Z"));
        SeededRandom random = new SeededRandom(4);
        wallet = new Wallet(clock, random);
        grants = new Grants(clock, wallet, new Inventory(clock, wallet));
        accounts = new Accounts(clock, random);
        campaigns = new Campaigns(clock, grants);
        codes = new PromoCodes(clock, random, accounts, campaigns, grants, KEY);
        player = data.player();
        load("""
                currencies: { gem: { kind: premium } }
                grant_sources: { promo_code: { allowed: [gem] } }
                """);
    }

    private void load(String yaml) {
        runner.inTransaction(dsl -> new CatalogImport(clock).importConfig(dsl, ConfigLoader.load(new ConfigSource("t.yaml", yaml)), ALICE));
    }

    private void campaign(String id, String more) {
        load("promo_campaign: { id: " + id + ", reward: [{ currency: gem, amount: 50 }], valid: { from: \"2027-01-15T00:00:00Z\", to: \"2027-02-01T00:00:00Z\" }, "
                + more + " }");
        runner.inTransaction(dsl -> {
            campaigns.approve(dsl, Kind.PROMO_CODE, id, BOB);
            campaigns.publish(dsl, Kind.PROMO_CODE, id, BOB);
            return null;
        });
    }

    private Redemption redeem(PlayerId who, String code, @Nullable String platform) {
        return runner.inPlayerTransaction(who, tx -> codes.redeem(tx, code, platform));
    }

    private List<String> generate(String campaign, int count) {
        return runner.inTransaction(dsl -> codes.generate(dsl, campaign, count, ALICE));
    }

    private long gems(PlayerId who) {
        return runner.inTransaction(dsl -> wallet.balances(dsl, who, Duration.ZERO)).stream().mapToLong(b -> b.amount().value()).sum();
    }

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    @Test
    void oneCodeForEveryone() {
        campaign("launch", "type: shared, code: STARLAUNCH, limits: { per_player: 2 }");
        assertThat(redeem(player, " star-launch", null).campaign()).isEqualTo("launch");
        redeem(player, "STARLAUNCH", null);
        assertThat(gems(player)).isEqualTo(100);
        assertThat(error(() -> redeem(player, "STARLAUNCH", null))).isInstanceOf(DomainError.Conflict.class);
        assertThat(error(() -> redeem(player, "STARLUNCH", null))).isInstanceOf(DomainError.NotFound.class);
        assertThat(error(() -> redeem(player, "?", null))).isInstanceOf(DomainError.NotFound.class);
        assertThat(error(() -> campaign("again", "type: shared, code: STARLAUNCH")).message()).contains("launch already uses this code");
        PlayerId late = data.player();
        clock.set(Instant.parse("2027-02-01T00:00:00Z"));
        assertThat(error(() -> redeem(late, "STARLAUNCH", null)).message()).contains("cannot be used now");
        assertThat(error(() -> generate("launch", 1)).message()).contains("one code for everyone");
    }

    @Test
    void singleUseCodes() {
        campaign("giveaway", "type: unique, codes: 5");
        List<String> batch = generate("giveaway", 3);
        assertThat(batch).doesNotHaveDuplicates().allMatch(code -> code.matches("([2-9A-HJ-NP-Z]{4}-){3}[2-9A-HJ-NP-Z]{4}"));
        List<String> stored = runner.inTransaction(dsl -> dsl.select(PROMO_CODE.CODE_HASH).from(PROMO_CODE).fetch(PROMO_CODE.CODE_HASH));
        assertThat(stored).hasSize(3).allMatch(hash -> hash.length() == 64);

        redeem(player, batch.getFirst().toLowerCase(java.util.Locale.ROOT), null);
        assertThat(gems(player)).isEqualTo(50);
        assertThat(error(() -> redeem(data.player(), batch.getFirst(), null)).message()).contains("already used");
        assertThat(error(() -> redeem(player, batch.get(1), null)).message()).as("one per player").contains("more codes");
        redeem(data.player(), batch.get(1), null);

        assertThat(error(() -> generate("giveaway", 3)).message()).contains("approved for 5 codes; 3 exist");
        assertThat(generate("giveaway", 2)).hasSize(2);
        PromoCodes otherKey = new PromoCodes(clock, new SeededRandom(1), accounts, campaigns, grants, KEY + "2");
        assertThat(error(() -> runner.inPlayerTransaction(player, tx -> otherKey.redeem(tx, batch.get(2), null)))).isInstanceOf(DomainError.NotFound.class);
        PromoCodes noKey = new PromoCodes(clock, new SeededRandom(1), accounts, campaigns, grants, null);
        assertThat(error(() -> runner.inTransaction(dsl -> noKey.generate(dsl, "giveaway", 1, ALICE))).message()).contains("server key");

        runner.inTransaction(dsl -> {
            campaigns.cancel(dsl, Kind.PROMO_CODE, "giveaway", BOB, "leaked");
            return null;
        });
        assertThat(error(() -> redeem(data.player(), batch.get(2), null))).isInstanceOf(DomainError.Conflict.class);
    }

    @Test
    void eligibility() {
        campaign("mobile", "type: shared, code: MOBILE, eligibility: { platforms: [APPLE, GOOGLE] }");
        assertThat(error(() -> redeem(player, "MOBILE", null))).isInstanceOf(DomainError.Forbidden.class);
        assertThat(error(() -> redeem(player, "MOBILE", "WEB"))).isInstanceOf(DomainError.Forbidden.class);
        redeem(player, "MOBILE", "APPLE");
    }

    @Test
    void limitsHoldUnderConcurrency() throws Exception {
        campaign("capped", "type: shared, code: CAPPED, limits: { total: 5 }");
        campaign("single", "type: unique, codes: 1");
        String code = generate("single", 1).getFirst();
        List<PlayerId> players = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            players.add(data.player());
        }
        try (var pool = Executors.newFixedThreadPool(6)) {
            assertThat(successes(pool.invokeAll(attempts(players, "CAPPED")))).isEqualTo(5);
            assertThat(successes(pool.invokeAll(attempts(players, code)))).isEqualTo(1);
        }
        assertThat(players.stream().mapToLong(this::gems).sum()).isEqualTo(6 * 50);
        assertThat(runner.inTransaction(dsl -> codes.redemptions(dsl, "capped")).intValue()).isEqualTo(5);
    }

    private List<Callable<Boolean>> attempts(List<PlayerId> players, String code) {
        return players.stream().<Callable<Boolean>>map(who -> () -> {
            try {
                redeem(who, code, null);
                return true;
            } catch (DomainException e) {
                assertThat(e.error()).isInstanceOf(DomainError.Conflict.class);
                return false;
            }
        }).toList();
    }

    private static long successes(List<Future<Boolean>> results) throws Exception {
        long count = 0;
        for (Future<Boolean> result : results) {
            count += result.get() ? 1 : 0;
        }
        return count;
    }
}
