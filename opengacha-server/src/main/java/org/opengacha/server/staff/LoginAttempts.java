package org.opengacha.server.staff;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Stops guessing. Failures count per name and address, so that somebody else's guesses do not
 * lock an operator out at once, and with more room per name and per address alone.
 */
final class LoginAttempts {

    private static final String KEY = "og:staff-failures:";
    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final int TOGETHER = 10;
    private static final int ALONE = 100;
    private static final RedisScript<Long> COUNT = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return n""", Long.class);

    private final StringRedisTemplate redis;

    LoginAttempts(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** @param name null for a token, which has none */
    void requireAllowed(@Nullable String name, String address) {
        limits(name, address).forEach((key, limit) -> {
            String failures = redis.opsForValue().get(key);
            if (failures != null && Integer.parseInt(failures) >= limit) {
                Long left = redis.getExpire(key, TimeUnit.SECONDS);
                throw new DomainException(new DomainError.RateLimited(Duration.ofSeconds(left == null || left < 1 ? 1 : left)));
            }
        });
    }

    void failed(@Nullable String name, String address) {
        limits(name, address).keySet().forEach(key -> redis.execute(COUNT, List.of(key), String.valueOf(WINDOW.toMillis())));
    }

    private static Map<String, Integer> limits(@Nullable String name, String address) {
        Map<String, Integer> limits = new LinkedHashMap<>();
        limits.put(KEY + "address:" + address, ALONE);
        if (name != null) {
            String who = Secrets.sha256(name.strip().toLowerCase(java.util.Locale.ROOT)); // people type passwords into the wrong field
            limits.put(KEY + "name:" + who, ALONE);
            limits.put(KEY + "both:" + who + ":" + address, TOGETHER);
        }
        return limits;
    }
}
