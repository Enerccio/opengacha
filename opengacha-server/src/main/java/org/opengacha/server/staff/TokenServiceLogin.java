package org.opengacha.server.staff;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.opengacha.server.admin.AdminRole;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks a service whose token it is: {@code POST {"token": "..."}}. It answers 200 with
 * {@code {"name": "alice", "roles": ["ADMIN"]}}, or 401, 403 or 404 for a token it does not accept.
 */
final class TokenServiceLogin implements StaffLogin.Token {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int CACHED = 1000;

    private final URI url;
    private final @Nullable String secret;
    private final Duration timeout;
    private final Duration cache;
    private final @Nullable String domain;
    private final Map<AdminRole, List<String>> roles;
    private final Clock clock;
    private final Map<String, Answer> answers = new LinkedHashMap<>() {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Answer> eldest) {
            return size() > CACHED;
        }
    };

    private record Answer(Optional<StaffMember> member, Instant until) {}

    TokenServiceLogin(StaffProperties.TokenService settings, Clock clock) {
        this.url = StaffProperties.secure(settings.url(), "token-service.url");
        this.secret = settings.secret();
        this.timeout = settings.timeout() == null ? Http.TIMEOUT : settings.timeout();
        this.cache = settings.cache() == null ? Duration.ofMinutes(1) : settings.cache();
        this.domain = settings.domain();
        this.roles = settings.roles() == null || settings.roles().isEmpty()
                ? Arrays.stream(AdminRole.values()).collect(Collectors.toMap(Function.identity(), role -> List.of(role.name()))) : settings.roles();
        this.clock = clock;
    }

    @Override
    public String id() {
        return "token-service";
    }

    @Override
    public Optional<StaffMember> token(String token) {
        String key = Secrets.sha256(token);
        synchronized (answers) {
            Answer known = answers.get(key);
            if (known != null && known.until().isAfter(clock.instant())) {
                return known.member();
            }
        }
        Optional<StaffMember> member = ask(token);
        synchronized (answers) {
            answers.remove(key); // so that it counts as new again
            answers.put(key, new Answer(member, clock.instant().plus(cache)));
        }
        return member;
    }

    private Optional<StaffMember> ask(String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(url).timeout(timeout).header("Content-Type", "application/json")
                .header("Accept", "application/json").POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("token", token))));
        if (secret != null && !secret.isBlank()) {
            request.header("Authorization", "Bearer " + secret);
        }
        HttpResponse<String> response = Http.send(request.build(), "The token service");
        return switch (response.statusCode()) {
            case 200 -> read(response.body());
            case 401, 403, 404 -> Optional.empty();
            default -> throw new Unavailable("The token service answered " + response.statusCode());
        };
    }

    private Optional<StaffMember> read(String body) {
        try {
            JsonNode answer = JSON.readTree(body);
            List<String> groups = answer.path("roles").valueStream().filter(JsonNode::isString).map(JsonNode::asString).toList();
            return StaffProperties.member(id(), answer.path("name").isString() ? answer.path("name").asString() : null, domain, groups, roles);
        } catch (JacksonException e) {
            throw new Unavailable("The token service did not answer with JSON", e);
        }
    }
}
