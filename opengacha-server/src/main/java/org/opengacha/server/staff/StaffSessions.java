package org.opengacha.server.staff;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.opengacha.server.admin.AdminRole;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Sessions of the admin API, in Valkey, for people who signed in with a password. */
public final class StaffSessions {

    /** Tells our tokens from everybody else's, which other logins may be asked about. */
    private static final String PREFIX = "ogs_";
    private static final String KEY = "og:staff-session:";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final StringRedisTemplate redis;
    private final StaffLogins logins;
    private final Clock clock;
    private final Duration length;

    public record Session(String token, Instant expiresAt) {}

    StaffSessions(StringRedisTemplate redis, StaffLogins logins, Clock clock, Duration length) {
        this.redis = redis;
        this.logins = logins;
        this.clock = clock;
        this.length = length;
    }

    public Session start(StaffMember member) {
        String token = PREFIX + Secrets.next();
        redis.opsForValue().set(KEY + Secrets.sha256(token), JSON.writeValueAsString(Map.of("name", member.name(), "login", member.login(),
                "version", member.version(), "roles", member.roles().stream().map(Enum::name).toList())), length);
        return new Session(token, clock.instant().plus(length));
    }

    /** Whose session it is, if it still counts. */
    public Optional<StaffMember> find(String token) {
        if (!issued(token)) {
            return Optional.empty();
        }
        String value = redis.opsForValue().get(KEY + Secrets.sha256(token));
        if (value == null) {
            return Optional.empty();
        }
        JsonNode session = JSON.readTree(value);
        List<JsonNode> roles = session.get("roles").valueStream().toList();
        StaffMember member = new StaffMember(session.get("name").asString(),
                roles.stream().map(role -> AdminRole.valueOf(role.asString())).collect(Collectors.toSet()), session.get("login").asString(),
                session.get("version").asInt());
        return logins.stillValid(member) ? Optional.of(member) : Optional.empty();
    }

    public void end(String token) {
        redis.delete(KEY + Secrets.sha256(token));
    }

    static boolean issued(String token) {
        return token.startsWith(PREFIX);
    }
}
