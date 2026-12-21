package org.opengacha.console;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code opengacha.console.*}.
 *
 * @param users who may sign in. Passwords carry their encoding as a prefix, such as
 *     {@code {bcrypt}$2a$...}; {@code {noop}} (plain text) is for local development only. With no
 *     users, nobody can sign in.
 * @param demoStore whether the demo store is on: a player's view of banners, pulls and shops,
 *     played as any player, with simulated purchases of premium currency. Off unless set; never
 *     turn it on in production.
 */
@ConfigurationProperties("opengacha.console")
public record ConsoleProperties(@Nullable List<User> users, @Nullable Boolean demoStore) {

    /**
     * A console user. The approvals of the catalog need two people: an author cannot approve their
     * own import.
     *
     * @param roles ADMIN (everything) or VIEWER (read only); ADMIN if omitted
     */
    public record User(String name, String password, @Nullable List<String> roles) {}

    public List<User> configuredUsers() {
        return users == null ? List.of() : users;
    }

    public boolean demoStoreEnabled() {
        return Boolean.TRUE.equals(demoStore);
    }
}
