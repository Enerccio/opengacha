package org.opengacha.rewards;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.DropTypesDef.OnAbandon;

/**
 * An opened chest or a world drop. The player owns it from the moment it opened; picking it up only
 * moves it into the account.
 *
 * @param abandonAt when it counts as abandoned; null if it waits forever
 */
public record DropView(UUID id, String type, State state, List<GrantLine> contents, OnAbandon onAbandon, Instant openedAt,
        @Nullable Instant abandonAt, @Nullable Instant closedAt) {

    public enum State {
        /** Waiting to be picked up. */
        OPEN,
        /** In the account. */
        CLAIMED,
        /** Sent to the inbox. */
        MAILED,
        /** Gone, as its type says. */
        EXPIRED
    }
}
