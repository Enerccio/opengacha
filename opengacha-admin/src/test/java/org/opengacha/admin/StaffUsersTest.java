package org.opengacha.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.Test;
import org.opengacha.admin.StaffChange.Action;
import org.opengacha.audit.Event;
import org.opengacha.audit.EventLog;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.SeededRandom;

/** Staff with a password in the database: two people let somebody in, one shuts them out. */
@PersistenceTest
class StaffUsersTest {

    private static final Actor ALICE = new Actor("alice");
    private static final Actor BOB = new Actor("bob");
    private static final String PASSWORD = "correct horse battery";
    private static final PasswordHashing HASHING = new PasswordHashing() {
        @Override
        public String hash(String password) {
            return "hash of " + password;
        }

        @Override
        public boolean matches(String password, String hash) {
            return hash.equals(hash(password));
        }
    };

    private final MutableClock clock = MutableClock.at("2027-01-15T00:00:00Z");
    private final StaffUsers staff = new StaffUsers(clock, new SeededRandom(7), HASHING, Set.of("VIEWER", "ADMIN"), Duration.ofDays(3));

    private StaffChange.Approved change(TransactionRunner runner, Action action, String name, Set<String> roles) {
        StaffChange change = runner.inTransaction(dsl -> staff.propose(dsl, action, name, roles, "because", ALICE));
        return runner.inTransaction(dsl -> staff.approve(dsl, change.id(), BOB));
    }

    private boolean signsIn(TransactionRunner runner, String name, String password) {
        return runner.inTransaction(dsl -> staff.authenticate(dsl, name, password)).isPresent();
    }

    private boolean sets(TransactionRunner runner, String name, String currentOrCode, String password) {
        return runner.inTransaction(dsl -> staff.setPassword(dsl, name, currentOrCode, password));
    }

    private static void refused(Class<? extends DomainError> why, org.assertj.core.api.ThrowableAssert.ThrowingCallable what) {
        assertThatExceptionOfType(DomainException.class).isThrownBy(what).satisfies(e -> assertThat(e.error()).isInstanceOf(why));
    }

    @Test
    void aUserNeedsTwoAdminsAndChoosesThePassword(TransactionRunner runner) {
        StaffChange asked = runner.inTransaction(dsl -> staff.propose(dsl, Action.CREATE, "carol", Set.of("VIEWER"), "new colleague", ALICE));
        refused(DomainError.Forbidden.class, () -> runner.inTransaction(dsl -> staff.approve(dsl, asked.id(), ALICE)));
        refused(DomainError.Forbidden.class, () -> runner.inTransaction(dsl -> staff.approve(dsl, asked.id(), new Actor("carol"))));
        List<StaffUser> all = runner.inTransaction(dsl -> staff.all(dsl));
        assertThat(all).isEmpty();

        String code = runner.inTransaction(dsl -> staff.approve(dsl, asked.id(), BOB)).setupCode();
        assertThat(code).hasSize(35);
        refused(DomainError.Conflict.class, () -> runner.inTransaction(dsl -> staff.approve(dsl, asked.id(), BOB)));
        assertThat(signsIn(runner, "carol", code)).as("a code is not a password").isFalse();
        refused(DomainError.Validation.class, () -> runner.inTransaction(dsl -> staff.setPassword(dsl, "carol", code, "too short")));
        assertThat(sets(runner, "carol", "wrong", PASSWORD)).isFalse();
        assertThat(sets(runner, "nobody", code, PASSWORD)).isFalse();
        assertThat(sets(runner, "Carol ", code, PASSWORD)).isTrue();
        assertThat(sets(runner, "carol", code, "another password")).as("used up").isFalse();
        assertThat(signsIn(runner, "CAROL", PASSWORD)).isTrue();
        assertThat(signsIn(runner, "carol", PASSWORD + "x")).isFalse();
        assertThat(signsIn(runner, "nobody", "nobody has this password")).isFalse();

        assertThat(sets(runner, "carol", PASSWORD, "another password")).as("with the current one").isTrue();
        assertThat(signsIn(runner, "carol", PASSWORD)).isFalse();
        List<Event> events = runner.inTransaction(dsl -> new EventLog().find(dsl, new EventLog.Filter(null, "staff_user_changed", null, true, null), 10));
        assertThat(events).hasSize(2).noneSatisfy(event -> assertThat(event.toString()).contains(PASSWORD));
    }

    @Test
    void aSetupCodeExpires(TransactionRunner runner) {
        String code = change(runner, Action.CREATE, "dave", Set.of("ADMIN")).setupCode();
        clock.advance(Duration.ofDays(3));
        assertThat(sets(runner, "dave", code, PASSWORD)).isFalse();
        String second = change(runner, Action.RESET_PASSWORD, "dave", Set.of()).setupCode();
        assertThat(sets(runner, "dave", second, PASSWORD)).isTrue();
    }

    @Test
    void everyChangeEndsTheSessionsFromBefore(TransactionRunner runner) {
        String code = change(runner, Action.CREATE, "erin", Set.of("VIEWER")).setupCode();
        runner.inTransaction(dsl -> staff.setPassword(dsl, "erin", code, PASSWORD));
        int before = runner.inTransaction(dsl -> staff.find(dsl, "erin")).orElseThrow().version();
        StaffChange.Approved promoted = change(runner, Action.ROLES, "erin", Set.of("ADMIN"));
        assertThat(promoted.setupCode()).isNull();
        StaffUser erin = runner.inTransaction(dsl -> staff.find(dsl, "erin")).orElseThrow();
        assertThat(erin.roles()).containsExactly("ADMIN");
        assertThat(erin.version()).isGreaterThan(before);

        assertThat(runner.inTransaction(dsl -> staff.disable(dsl, "erin", "left", ALICE)).disabled()).isTrue();
        assertThat(signsIn(runner, "erin", PASSWORD)).isFalse();
        change(runner, Action.ENABLE, "erin", Set.of());
        assertThat(signsIn(runner, "erin", PASSWORD)).isTrue();
    }

    @Test
    void impossibleChangesAreRefused(TransactionRunner runner) {
        refused(DomainError.NotFound.class, () -> runner.inTransaction(dsl -> staff.propose(dsl, Action.ROLES, "nobody", Set.of("ADMIN"), "x", ALICE)));
        refused(DomainError.Validation.class, () -> runner.inTransaction(dsl -> staff.propose(dsl, Action.CREATE, "Upper", Set.of("ADMIN"), "x", ALICE)));
        refused(DomainError.Validation.class, () -> runner.inTransaction(dsl -> staff.propose(dsl, Action.CREATE, "frank", Set.of("KING"), "x", ALICE)));
        refused(DomainError.Validation.class, () -> runner.inTransaction(dsl -> staff.propose(dsl, Action.CREATE, "frank", Set.of(), "x", ALICE)));
        refused(DomainError.Validation.class, () -> runner.inTransaction(dsl -> staff.propose(dsl, Action.CREATE, "frank", Set.of("ADMIN"), " ", ALICE)));
        StaffChange first = runner.inTransaction(dsl -> staff.propose(dsl, Action.CREATE, "frank", Set.of("ADMIN"), "x", ALICE));
        StaffChange second = runner.inTransaction(dsl -> staff.propose(dsl, Action.CREATE, "frank", Set.of("VIEWER"), "x", ALICE));
        runner.inTransaction(dsl -> staff.approve(dsl, first.id(), BOB));
        refused(DomainError.Conflict.class, () -> runner.inTransaction(dsl -> staff.approve(dsl, second.id(), BOB)));
        assertThat(runner.inTransaction(dsl -> staff.reject(dsl, second.id(), ALICE, "twice")).state()).isEqualTo(Proposal.State.REJECTED);
        assertThatThrownBy(() -> runner.inTransaction(dsl -> dsl.execute("update staff_change set state = 'PROPOSED', decided_by = null, decided_at = null")))
                .as("not even by hand").isInstanceOf(DataAccessException.class);
    }
}
