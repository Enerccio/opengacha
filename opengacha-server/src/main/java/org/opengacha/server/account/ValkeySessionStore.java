package org.opengacha.server.account;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.opengacha.account.LoginIdentity;
import org.opengacha.account.Session;
import org.opengacha.account.SessionStore;
import org.opengacha.common.id.PlayerId;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Sessions in Valkey. Each session is a key {@code og:session:<token hash>} with the session's
 * lifetime as its TTL; {@code og:player-sessions:<player>} lists a player's token hashes so all of
 * them can be revoked at once.
 */
public final class ValkeySessionStore implements SessionStore {

    private static final String SESSION = "og:session:";
    private static final String PLAYER = "og:player-sessions:";

    private final StringRedisTemplate redis;

    public ValkeySessionStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public void put(String tokenHash, Session session, Duration ttl) {
        String value = String.join("|", Long.toString(session.player().value()), session.issuedAt().toString(),
                session.expiresAt().toString(), session.identity().provider(), session.identity().subject());
        redis.opsForValue().set(SESSION + tokenHash, value, ttl);
        String index = PLAYER + session.player().value();
        redis.opsForSet().add(index, tokenHash);
        Long current = redis.getExpire(index);
        if (current == null || current < ttl.toSeconds()) {
            redis.expire(index, ttl);
        }
    }

    @Override
    public Optional<Session> get(String tokenHash) {
        String value = redis.opsForValue().get(SESSION + tokenHash);
        if (value == null) {
            return Optional.empty();
        }
        String[] parts = value.split("\\|", 5);
        return Optional.of(new Session(new PlayerId(Long.parseLong(parts[0])), new LoginIdentity(parts[3], parts[4]),
                Instant.parse(parts[1]), Instant.parse(parts[2])));
    }

    @Override
    public void remove(String tokenHash) {
        redis.delete(SESSION + tokenHash);
    }

    @Override
    public void removeAll(PlayerId player) {
        String index = PLAYER + player.value();
        Set<String> hashes = redis.opsForSet().members(index);
        if (hashes != null && !hashes.isEmpty()) {
            redis.delete(hashes.stream().map(hash -> SESSION + hash).toList());
        }
        redis.delete(index);
    }
}
