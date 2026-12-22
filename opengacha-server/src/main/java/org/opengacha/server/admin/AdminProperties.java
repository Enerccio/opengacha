package org.opengacha.server.admin;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.opengacha.admin.RoleLimits;
import org.opengacha.server.web.BearerTokens;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The admin API, under {@code opengacha.admin}. With no users nobody can use it.
 *
 * @param users who may use it, by name. The name is recorded with everything they do, and decides
 *     who counts as a second person, so give someone the same name here and in the console
 * @param limits what a role may give away alone in 24 hours, by role, then currency or
 *     {@code "[item:*]"}. A role without an entry has no limit of its own; one with an entry can
 *     only propose what the entry does not list
 */
@ConfigurationProperties("opengacha.admin")
public record AdminProperties(@Nullable Map<String, User> users, @Nullable Map<AdminRole, Map<String, Long>> limits) {

    /**
     * @param tokenSha256 SHA-256 (hex) of the tokens they may present; two while one replaces the other
     * @param roles what they may do; VIEWER if omitted
     */
    public record User(@Nullable List<String> tokenSha256, @Nullable Set<AdminRole> roles) {}

    BearerTokens tokens() {
        BearerTokens tokens = new BearerTokens("opengacha.admin.users");
        if (users != null) {
            users.forEach((name, user) -> tokens.add(name, user.tokenSha256()));
        }
        return tokens;
    }

    Set<AdminRole> roles(String name) {
        User user = users == null ? null : users.get(name);
        return user == null || user.roles() == null || user.roles().isEmpty() ? Set.of(AdminRole.VIEWER) : Set.copyOf(user.roles());
    }

    /** The limits of somebody with these roles: the higher one where two roles have one, none if a role has none. */
    public RoleLimits limits(Set<AdminRole> roles) {
        List<AdminRole> granting = roles.stream().filter(role -> role == AdminRole.SUPPORT || role == AdminRole.ADMIN).toList();
        if (limits == null || granting.stream().anyMatch(role -> !limits.containsKey(role))) {
            return RoleLimits.NONE;
        }
        return new RoleLimits(granting.stream().flatMap(role -> limits.get(role).entrySet().stream())
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, Math::max)));
    }
}
