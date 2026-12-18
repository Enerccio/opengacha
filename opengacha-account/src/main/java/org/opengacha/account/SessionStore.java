package org.opengacha.account;

import java.time.Duration;
import java.util.Optional;
import org.opengacha.common.id.PlayerId;

/**
 * Where sessions live, keyed by the SHA-256 of their token. Sessions are not source-of-truth
 * data: losing them only means logging in again, so they can live in a cache such as Valkey.
 */
public interface SessionStore {

    void put(String tokenHash, Session session, Duration ttl);

    Optional<Session> get(String tokenHash);

    void remove(String tokenHash);

    /** Removes every session of the player. */
    void removeAll(PlayerId player);
}
