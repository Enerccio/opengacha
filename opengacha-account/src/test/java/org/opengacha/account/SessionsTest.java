package org.opengacha.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.testing.MutableClock;

class SessionsTest {

    private static final PlayerId ALICE = PlayerId.of(new RegionId(1), 7);
    private static final PlayerId BOB = PlayerId.of(new RegionId(1), 8);
    private static final LoginIdentity IDENTITY = new LoginIdentity("dev", "alice");

    private final MutableClock clock = MutableClock.atDefaultStart();
    private final InMemorySessionStore store = new InMemorySessionStore(clock);
    private final Sessions sessions = new Sessions(store, clock, Duration.ofDays(30));

    @Test
    void issuedTokensResolveUntilTheyExpire() {
        IssuedSession issued = sessions.issue(ALICE, IDENTITY);

        assertThat(issued.token()).startsWith("ogs_").hasSize(4 + 43);
        assertThat(sessions.resolve(issued.token())).contains(issued.session());
        assertThat(issued.session().expiresAt()).isEqualTo(MutableClock.DEFAULT_START.plus(Duration.ofDays(30)));

        clock.advance(Duration.ofDays(30));
        assertThat(sessions.resolve(issued.token())).isEmpty();
    }

    @Test
    void onlyTheHashIsStoredAndTheTokenIsNotPrinted() {
        IssuedSession issued = sessions.issue(ALICE, IDENTITY);

        assertThat(store.get(issued.token())).isEmpty();
        assertThat(store.get(Sessions.hash(issued.token()))).isPresent();
        assertThat(issued.toString()).doesNotContain(issued.token());
    }

    @Test
    void tokensAreUnique() {
        assertThat(sessions.issue(ALICE, IDENTITY).token()).isNotEqualTo(sessions.issue(ALICE, IDENTITY).token());
    }

    @Test
    void revokingOneOrAll() {
        IssuedSession first = sessions.issue(ALICE, IDENTITY);
        IssuedSession second = sessions.issue(ALICE, IDENTITY);
        IssuedSession other = sessions.issue(BOB, IDENTITY);

        sessions.revoke(first.token());
        assertThat(sessions.resolve(first.token())).isEmpty();
        assertThat(sessions.resolve(second.token())).isPresent();

        sessions.revokeAll(ALICE);
        assertThat(sessions.resolve(second.token())).isEmpty();
        assertThat(sessions.resolve(other.token())).isPresent();
    }

    @Test
    void garbageDoesNotResolve() {
        assertThat(sessions.resolve("")).isEmpty();
        assertThat(sessions.resolve("ogs_nope")).isEmpty();
        assertThat(sessions.resolve("Bearer x".repeat(50))).isEmpty();
    }
}
