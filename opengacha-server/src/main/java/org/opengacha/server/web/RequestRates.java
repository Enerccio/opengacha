package org.opengacha.server.web;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.opengacha.common.id.PlayerId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Counts requests in Valkey, for all servers together: {@code og:rate:<subject>}, which starts with
 * the first request and expires a minute later.
 */
public final class RequestRates {

    private static final String KEY = "og:rate:";
    private static final Duration WINDOW = Duration.ofMinutes(1);
    /** Counting and setting the expiry are one step, so a crash cannot leave a counter that never expires. */
    private static final RedisScript<Long> COUNT = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return n""", Long.class);

    private final StringRedisTemplate redis;
    private final int perPlayer;
    private final int perAddress;

    RequestRates(StringRedisTemplate redis, LimitsProperties limits) {
        this.redis = redis;
        this.perPlayer = limits.perPlayer();
        this.perAddress = limits.perAddress();
    }

    /** Counts a player's request; when it is one too many, how long to wait. */
    public Optional<Duration> player(PlayerId player) {
        return count("player:" + player.value(), perPlayer);
    }

    /** The same for a request without a session, by address. */
    public Optional<Duration> address(String address) {
        return count("address:" + address, perAddress);
    }

    private Optional<Duration> count(String subject, int limit) {
        if (limit <= 0) {
            return Optional.empty();
        }
        Long count = redis.execute(COUNT, List.of(KEY + subject), String.valueOf(WINDOW.toMillis()));
        if (count == null || count <= limit) {
            return Optional.empty();
        }
        Long left = redis.getExpire(KEY + subject, TimeUnit.SECONDS);
        return Optional.of(Duration.ofSeconds(left == null || left < 1 ? 1 : left));
    }
}
