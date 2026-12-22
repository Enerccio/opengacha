package org.opengacha.rewards;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A mail in a player's inbox.
 *
 * @param id a campaign ID or the UUID of a single mail
 * @param claimedAt when its attachments were taken, or it was dismissed if it has none
 */
public record MailView(String id, String title, String body, List<GrantLine> attachments, Instant sentAt, @Nullable Instant expiresAt,
        @Nullable Instant claimedAt) {}
