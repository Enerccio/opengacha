package org.opengacha.account;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.opengacha.common.id.PlayerId;

/** Sessions in this JVM only: for tests and single-node development. */
public final class InMemorySessionStore implements SessionStore {

    private final Clock clock;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    public InMemorySessionStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public void put(String tokenHash, Session session, Duration ttl) {
        sessions.put(tokenHash, session);
    }

    @Override
    public Optional<Session> get(String tokenHash) {
        Session session = sessions.get(tokenHash);
        if (session != null && !clock.instant().isBefore(session.expiresAt())) {
            sessions.remove(tokenHash);
            return Optional.empty();
        }
        return Optional.ofNullable(session);
    }

    @Override
    public void remove(String tokenHash) {
        sessions.remove(tokenHash);
    }

    @Override
    public void removeAll(PlayerId player) {
        sessions.values().removeIf(session -> session.player().equals(player));
    }
}
