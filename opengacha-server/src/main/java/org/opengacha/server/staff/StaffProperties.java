package org.opengacha.server.staff;

import java.net.URI;
import java.time.Duration;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.opengacha.server.admin.AdminRole;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How operators sign in, under {@code opengacha.staff}, besides the users in the configuration
 * itself. Every login is off until its {@code enabled} is true; any number can be on.
 *
 * @param session how long a sign-in lasts; 8 hours if omitted
 * @param url the console's address as browsers see it, such as {@code https://admin.example.com};
 *     needed for Entra and CAS, which send the browser back there
 */
@ConfigurationProperties("opengacha.staff")
public record StaffProperties(@Nullable Duration session, @Nullable URI url, @Nullable Database database, @Nullable TokenService tokenService,
        @Nullable Entra entra, @Nullable ActiveDirectory activeDirectory, @Nullable Cas cas) {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._@+-]{0,63}");

    public StaffProperties {
        session = session == null ? Duration.ofHours(8) : session;
    }

    /** @param setupCode how long the code for a new user or a forgotten password works; 3 days if omitted */
    public record Database(boolean enabled, @Nullable Duration setupCode) {}

    /**
     * A service of your own that knows whose token it is.
     *
     * @param secret sent to it as a bearer token, so that it knows who asks
     * @param cache how long an answer is believed, and so how long a revoked token may still work; 1 minute if omitted
     * @param roles which of the service's roles give which role here; if omitted, they have the same names
     */
    public record TokenService(boolean enabled, @Nullable URI url, @Nullable String secret, @Nullable Duration timeout, @Nullable Duration cache,
            @Nullable String domain, @Nullable Map<AdminRole, List<String>> roles) {
        @Override
        public String toString() {
            return "TokenService[url=" + url + "]"; // never the secret
        }
    }

    /**
     * Microsoft Entra ID.
     *
     * @param tenant the tenant's ID, a GUID
     * @param authority Microsoft's sign-in address; only national clouds have another one
     * @param domain removed from names, so that alice@example.com is alice
     * @param roles which of the application's roles, or IDs of groups, give which role here
     */
    public record Entra(boolean enabled, @Nullable String tenant, @Nullable String clientId, @Nullable String clientSecret, @Nullable URI authority,
            @Nullable String domain, @Nullable Map<AdminRole, List<String>> roles) {
        @Override
        public String toString() {
            return "Entra[tenant=" + tenant + ", clientId=" + clientId + "]"; // never the secret
        }
    }

    /**
     * @param domain such as corp.example.com; also removed from names
     * @param url such as ldaps://dc1.corp.example.com
     * @param rootDn where to look for users; the whole domain if omitted
     * @param plainText allows ldap://, which sends passwords unencrypted
     * @param roles which groups, by common name, give which role here
     */
    public record ActiveDirectory(boolean enabled, @Nullable String domain, @Nullable URI url, @Nullable String rootDn, boolean plainText,
            @Nullable Map<AdminRole, List<String>> roles) {}

    /**
     * A CAS server, protocol version 3.
     *
     * @param server such as https://sso.example.com/cas
     * @param label what the sign-in button says
     * @param attribute the attribute that holds the user's roles or groups; memberOf if omitted
     */
    public record Cas(boolean enabled, @Nullable URI server, @Nullable String label, @Nullable String attribute, @Nullable String domain,
            @Nullable Map<AdminRole, List<String>> roles) {}

    // ---------------------------------------------------------------- shared by the logins

    static <T> T required(@Nullable T value, String path) {
        if (value == null || value instanceof String text && text.isBlank()) {
            throw new IllegalStateException("opengacha.staff." + path + " is required");
        }
        return value;
    }

    /** An address that passwords or proofs of identity go to: encrypted, unless it is on this computer. */
    static URI secure(@Nullable URI url, String path) {
        URI found = required(url, path);
        boolean local = found.getHost() != null && Set.of("localhost", "127.0.0.1", "[::1]").contains(found.getHost());
        if (found.getHost() == null || !"https".equals(found.getScheme()) && !(local && "http".equals(found.getScheme()))) {
            throw new IllegalStateException("opengacha.staff." + path + " must be an https:// address");
        }
        return found;
    }

    static Map<AdminRole, List<String>> mapping(@Nullable Map<AdminRole, List<String>> roles, String path) {
        if (roles == null || roles.isEmpty()) {
            throw new IllegalStateException("opengacha.staff." + path + ".roles is required: nobody would get in");
        }
        return roles;
    }

    /** The name we use for somebody: lower case, without the domain. Empty if it cannot be one. */
    static Optional<String> name(@Nullable String name, @Nullable String domain) {
        if (name == null) {
            return Optional.empty();
        }
        String plain = name.strip().toLowerCase(Locale.ROOT);
        if (domain != null && !domain.isBlank() && plain.endsWith("@" + domain.toLowerCase(Locale.ROOT))) {
            plain = plain.substring(0, plain.length() - domain.length() - 1);
        }
        return NAME.matcher(plain).matches() ? Optional.of(plain) : Optional.empty();
    }

    /** The operator, if any of their groups has a role here; upper and lower case are the same. */
    static Optional<StaffMember> member(String login, @Nullable String name, @Nullable String domain, Collection<String> groups,
            Map<AdminRole, List<String>> mapping) {
        Set<AdminRole> roles = EnumSet.noneOf(AdminRole.class);
        mapping.forEach((role, granting) -> {
            if (granting.stream().anyMatch(wanted -> groups.stream().anyMatch(wanted::equalsIgnoreCase))) {
                roles.add(role);
            }
        });
        return roles.isEmpty() ? Optional.empty() : name(name, domain).map(plain -> new StaffMember(plain, roles, login, 0));
    }
}
