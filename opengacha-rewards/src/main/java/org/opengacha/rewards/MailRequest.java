package org.opengacha.rewards;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A mail to one player.
 *
 * @param grant what is attached (its lines may be empty), who sends it, and the reference that
 *     makes sending idempotent
 * @param expiresAt when it disappears, claimed or not; null for never
 */
public record MailRequest(GrantRequest grant, String title, String body, @Nullable Instant expiresAt) {

    public static final int MAX_TITLE = 200;
    public static final int MAX_BODY = 10_000;
}
