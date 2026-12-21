package org.opengacha.payments.store;

import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.PlayerId;

/**
 * The player ID a client attaches to a purchase, so that nobody else can redeem its receipt:
 * {@code appAccountToken} for Apple, {@code obfuscatedAccountId} for Google. Either the decimal
 * player ID, or (Apple takes only UUIDs) a UUID whose low 64 bits are the player ID.
 */
public final class AccountToken {

    private AccountToken() {}

    public static UUID uuid(PlayerId player) {
        return new UUID(0, player.value());
    }

    /** The player a token names; null if it has none or is something of the game's own. */
    public static @Nullable PlayerId parse(@Nullable String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            if (token.length() == 36) {
                UUID uuid = UUID.fromString(token);
                return uuid.getMostSignificantBits() == 0 ? new PlayerId(uuid.getLeastSignificantBits()) : null;
            }
            return new PlayerId(Long.parseLong(token));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
