package org.opengacha.persistence;

import org.jooq.DSLContext;
import org.opengacha.common.id.PlayerId;

/**
 * An open transaction that holds the row lock of one player. Only {@link TransactionRunner} can
 * create it, so any code that receives one can rely on the lock being held: no other transaction
 * can change this player's data until this one ends.
 *
 * <p>Repositories that read or write player data take a {@code PlayerTransaction} parameter
 * instead of a bare {@link DSLContext}.
 */
public final class PlayerTransaction {

    private final DSLContext dsl;
    private final PlayerId playerId;

    PlayerTransaction(DSLContext dsl, PlayerId playerId) {
        this.dsl = dsl;
        this.playerId = playerId;
    }

    public DSLContext dsl() {
        return dsl;
    }

    /** The player whose lock this transaction holds. */
    public PlayerId playerId() {
        return playerId;
    }
}
