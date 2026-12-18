package org.opengacha.persistence;

import static org.opengacha.persistence.jooq.Tables.PLAYER;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.jooq.SQLDialect;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.PlayerId;

/**
 * Runs work in explicit database transactions.
 *
 * <p>The work commits when it returns and rolls back when it throws anything. Transactions do not
 * nest: starting one inside another is a programming error and fails immediately, so a unit of
 * work can never commit partially.
 */
public final class TransactionRunner {

    private static final ScopedValue<Boolean> ACTIVE = ScopedValue.newInstance();

    private final DataSource dataSource;

    public TransactionRunner(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** Runs {@code work} in one transaction. */
    public <T> T inTransaction(TransactionWork<T> work) {
        if (ACTIVE.isBound()) {
            throw new IllegalStateException("Nested transactions are not supported");
        }
        return ScopedValue.where(ACTIVE, Boolean.TRUE).call(() -> run(work));
    }

    /**
     * Runs {@code work} in one transaction that first locks the player's row
     * ({@code SELECT ... FOR UPDATE}). Concurrent transactions for the same player wait for each
     * other; transactions for different players do not.
     *
     * @throws DomainException with {@link DomainError.NotFound} if the player does not exist
     */
    public <T> T inPlayerTransaction(PlayerId playerId, PlayerWork<T> work) {
        return inTransaction(dsl -> {
            boolean found = dsl.select(PLAYER.PLAYER_ID)
                    .from(PLAYER)
                    .where(PLAYER.PLAYER_ID.eq(playerId.value()))
                    .forUpdate()
                    .fetchOptional()
                    .isPresent();
            if (!found) {
                throw new DomainException(new DomainError.NotFound("Player", playerId.toString()));
            }
            return work.execute(new PlayerTransaction(dsl, playerId));
        });
    }

    private <T> T run(TransactionWork<T> work) {
        try (Connection connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                T result = work.execute(DSL.using(connection, SQLDialect.POSTGRES));
                connection.commit();
                return result;
            } catch (Throwable failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new DataAccessException("Database transaction failed", e);
        }
    }
}
