package org.opengacha.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.opengacha.persistence.jooq.Tables.LOGIN_IDENTITY;

import java.util.List;
import org.jooq.DSLContext;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.ScriptedRandom;
import org.opengacha.testing.SeededRandom;
import org.opengacha.testing.TestData;

@PersistenceTest
class AccountsTest {

    private static final LoginIdentity ALICE = new LoginIdentity("dev", "alice");
    private static final Actor SUPPORT = new Actor("support-7");

    private TransactionRunner runner;
    private Accounts accounts;
    private AccountAdministration admin;
    private RegionId europe;
    private RegionId asia;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        accounts = new Accounts(clock, new SeededRandom(1));
        admin = new AccountAdministration(clock);
        europe = data.region("europe", "Europe/Berlin");
        asia = data.region("asia", "Asia/Tokyo");
    }

    private Account create(RegionId region, LoginIdentity identity) {
        return runner.inTransaction(dsl -> accounts.create(dsl, region, identity, "  Alice  ", "de"));
    }

    private java.util.Optional<Account> byIdentity(LoginIdentity identity, RegionId region) {
        return runner.inTransaction(dsl -> accounts.findByIdentity(dsl, identity, region));
    }

    private List<Account> directory(LoginIdentity identity) {
        return runner.inTransaction(dsl -> accounts.directory(dsl, identity));
    }

    private List<AccountChange> history(PlayerId player) {
        return runner.inTransaction(dsl -> admin.history(dsl, player));
    }

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    @Test
    void createsAnAccountInTheRegion() {
        Account account = create(europe, ALICE);

        assertThat(account.id().region()).isEqualTo(europe);
        assertThat(account.region()).isEqualTo(europe);
        assertThat(account.accountClass()).isEqualTo(AccountClass.PLAYER);
        assertThat(account.ageStatus()).isEqualTo(AgeStatus.UNKNOWN);
        assertThat(account.displayName()).isEqualTo("Alice");
        assertThat(account.jurisdiction()).isEqualTo("DE");
        assertThat(account.createdAt()).isEqualTo(MutableClock.DEFAULT_START);
        assertThat(byIdentity(ALICE, europe)).contains(account);
    }

    @Test
    void oneAccountPerIdentityAndRegion() {
        Account inEurope = create(europe, ALICE);

        assertThat(error(() -> create(europe, ALICE))).isInstanceOf(DomainError.Conflict.class);
        Account inAsia = create(asia, ALICE);

        assertThat(directory(ALICE)).containsExactly(inEurope, inAsia);
        assertThat(directory(new LoginIdentity("dev", "bob"))).isEmpty();
    }

    @Test
    void playerIdsAreRandomAndRetriedOnCollision(MutableClock clock) {
        Accounts scripted = new Accounts(clock, ScriptedRandom.of(42, 42, 0, 43));

        PlayerId first = runner.inTransaction(dsl -> scripted.create(dsl, europe, ALICE, null, null)).id();
        PlayerId second = runner.inTransaction(dsl -> scripted.create(dsl, europe, new LoginIdentity("dev", "bob"), null, null)).id();

        assertThat(first).isEqualTo(PlayerId.of(europe, 42));
        assertThat(second).as("42 is taken and 0 is not a valid number").isEqualTo(PlayerId.of(europe, 43));
    }

    @Test
    void validatesInput() {
        assertThat(error(() -> runner.inTransaction(dsl -> accounts.create(dsl, new RegionId(99), ALICE, null, null))))
                .isInstanceOf(DomainError.NotFound.class);
        assertThat(error(() -> runner.inTransaction(dsl -> accounts.create(dsl, europe, ALICE, "x".repeat(33), null))))
                .isEqualTo(new DomainError.Validation("display_name", "The display name must be 1 to 32 characters"));
        assertThat(error(() -> runner.inTransaction(dsl -> accounts.create(dsl, europe, ALICE, "bad\u202Ename", null))))
                .isEqualTo(new DomainError.Validation("display_name", "The display name must not contain control or formatting characters"));
        assertThat(error(() -> runner.inTransaction(dsl -> accounts.create(dsl, europe, ALICE, null, "XX"))))
                .isEqualTo(new DomainError.Validation("jurisdiction", "not an ISO 3166-1 alpha-2 country code: 'XX'"));
    }

    @Test
    void identitiesCanBeLinkedButNotMoved(DSLContext owner) {
        Account account = create(europe, ALICE);
        LoginIdentity second = new LoginIdentity("other", "alice-elsewhere");

        runner.inPlayerTransaction(account.id(), tx -> {
            accounts.link(tx, second);
            return null;
        });

        assertThat(byIdentity(second, europe)).contains(account);
        assertThat(error(() -> runner.inPlayerTransaction(account.id(), tx -> {
            accounts.link(tx, second);
            return null;
        }))).isInstanceOf(DomainError.Conflict.class);
        assertThatExceptionOfType(DataAccessException.class)
                .isThrownBy(() -> owner.update(LOGIN_IDENTITY).set(LOGIN_IDENTITY.SUBJECT, "mallory").execute())
                .withMessageContaining("login_identity is append-only");
    }

    @Test
    void thePlayerDeclaresTheirAgeOnce() {
        Account account = create(europe, ALICE);

        Account declared = runner.inPlayerTransaction(account.id(), tx -> accounts.declareAge(tx, AgeStatus.ADULT));

        assertThat(declared.ageStatus()).isEqualTo(AgeStatus.ADULT);
        assertThat(error(() -> runner.inPlayerTransaction(account.id(), tx -> accounts.declareAge(tx, AgeStatus.MINOR))))
                .isInstanceOf(DomainError.Conflict.class);
        assertThat(history(account.id()))
                .singleElement()
                .satisfies(change -> {
                    assertThat(change.field()).isEqualTo("age_status");
                    assertThat(change.newValue()).isEqualTo("ADULT");
                    assertThat(change.changedBy()).isEqualTo("player:" + account.id());
                });
    }

    @Test
    void adminChangesAreLoggedWithAReason() {
        Account account = create(europe, ALICE);

        runner.inPlayerTransaction(account.id(), tx -> {
            admin.changeClass(tx, AccountClass.STREAMER, SUPPORT, "partner programme");
            admin.setAgeStatus(tx, AgeStatus.MINOR, true, SUPPORT, "guardian contacted support");
            admin.setAgeStatus(tx, AgeStatus.ADULT, true, SUPPORT, "turned 18");
            admin.setJurisdiction(tx, "fr", SUPPORT, "moved");
            admin.changeClass(tx, AccountClass.STREAMER, SUPPORT, "no change");
            return null;
        });

        Account after = runner.inTransaction(dsl -> accounts.find(dsl, account.id())).orElseThrow();
        assertThat(after.accountClass()).isEqualTo(AccountClass.STREAMER);
        assertThat(after.ageStatus()).isEqualTo(AgeStatus.ADULT);
        assertThat(after.guardianConsent()).as("consent only applies to minors").isFalse();
        assertThat(after.jurisdiction()).isEqualTo("FR");
        List<AccountChange> history = runner.inTransaction(dsl -> admin.history(dsl, account.id()));
        assertThat(history).extracting(change -> change.field() + ": " + change.oldValue() + " -> " + change.newValue())
                .containsExactly(
                        "account_class: PLAYER -> STREAMER",
                        "age_status: UNKNOWN -> MINOR",
                        "guardian_consent: false -> true",
                        "age_status: MINOR -> ADULT",
                        "guardian_consent: true -> false",
                        "jurisdiction: DE -> FR");
        assertThat(history).allSatisfy(change -> assertThat(change.changedBy()).isEqualTo("support-7"));

        assertThat(error(() -> runner.inPlayerTransaction(account.id(), tx -> {
            admin.changeClass(tx, AccountClass.TESTER, SUPPORT, " ");
            return null;
        }))).isInstanceOf(DomainError.Validation.class);
    }
}
