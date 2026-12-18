package org.opengacha.account;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import org.opengacha.common.id.PlayerId;

/**
 * Issues and resolves session tokens.
 *
 * <p>A token is {@code ogs_} plus 32 bytes from {@link SecureRandom}, always, whatever random
 * source the rest of the server uses: a predictable token would be a login for someone else.
 * Only the token's SHA-256 is stored.
 */
public final class Sessions {

    private static final String PREFIX = "ogs_";
    private static final int TOKEN_BYTES = 32;

    private final SessionStore store;
    private final Clock clock;
    private final Duration ttl;
    private final SecureRandom random = new SecureRandom();

    public Sessions(SessionStore store, Clock clock, Duration ttl) {
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("Session lifetime must be positive");
        }
        this.store = store;
        this.clock = clock;
        this.ttl = ttl;
    }

    public IssuedSession issue(PlayerId player, LoginIdentity identity) {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String token = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant now = clock.instant();
        Session session = new Session(player, identity, now, now.plus(ttl));
        store.put(hash(token), session, ttl);
        return new IssuedSession(token, session);
    }

    /** The session of {@code token}, if it exists and has not expired. */
    public Optional<Session> resolve(String token) {
        if (token == null || !token.startsWith(PREFIX) || token.length() > 100) {
            return Optional.empty();
        }
        return store.get(hash(token)).filter(session -> clock.instant().isBefore(session.expiresAt()));
    }

    public void revoke(String token) {
        store.remove(hash(token));
    }

    public void revokeAll(PlayerId player) {
        store.removeAll(player);
    }

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
