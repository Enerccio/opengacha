package org.opengacha.server.rewards;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.promo.AttemptLimiter;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Counts wrong codes in Valkey, for all servers together: {@code og:promo-wrong:<subject>}, which expires after the window. */
final class ValkeyAttemptLimiter implements AttemptLimiter {

    private static final String KEY = "og:promo-wrong:";

    private final StringRedisTemplate redis;
    private final int perPlayer;
    private final int perAddress;
    private final Duration window;

    ValkeyAttemptLimiter(StringRedisTemplate redis, int perPlayer, int perAddress, Duration window) {
        this.redis = redis;
        this.perPlayer = perPlayer;
        this.perAddress = perAddress;
        this.window = window;
    }

    @Override
    public void check(String subject) {
        String count = redis.opsForValue().get(KEY + subject);
        if (count != null && Long.parseLong(count) >= (subject.startsWith("player:") ? perPlayer : perAddress)) {
            Long left = redis.getExpire(KEY + subject, TimeUnit.SECONDS);
            throw new DomainException(new DomainError.RateLimited(Duration.ofSeconds(left == null || left < 1 ? 1 : left)));
        }
    }

    @Override
    public void failed(String subject) {
        // the key is created with its expiry first, so a crash in between cannot leave one that never expires
        redis.opsForValue().setIfAbsent(KEY + subject, "0", window);
        redis.opsForValue().increment(KEY + subject);
    }
}
