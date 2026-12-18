package org.opengacha.persistence;

import static org.opengacha.persistence.jooq.Tables.IDEMPOTENCY;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.function.Supplier;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.IdempotencyKey;

/**
 * Stores the response of an idempotent request in the same transaction as the work itself, so a
 * retry returns the first attempt's response instead of doing the work twice.
 *
 * <p>Because every call needs a {@link PlayerTransaction}, two requests with the same key can
 * never run at the same time: the second waits for the player lock, then finds the stored
 * response.
 */
public final class IdempotencyStore {

    private final Clock clock;

    public IdempotencyStore(Clock clock) {
        this.clock = clock;
    }

    /**
     * Returns the stored response for {@code key}, or runs {@code action} and stores what it
     * returns. If the transaction rolls back, nothing is stored and the key can be used again.
     *
     * @throws DomainException with {@link DomainError.Conflict} if the key was used for a
     *     different request
     */
    public String execute(PlayerTransaction tx, IdempotencyKey key, RequestHash requestHash, Supplier<String> action) {
        Optional<String> stored = find(tx, key, requestHash);
        if (stored.isPresent()) {
            return stored.get();
        }
        String response = action.get();
        store(tx, key, requestHash, response);
        return response;
    }

    /**
     * The stored response for {@code key}, if the request was already handled.
     *
     * @throws DomainException with {@link DomainError.Conflict} if the key was used for a
     *     different request
     */
    public Optional<String> find(PlayerTransaction tx, IdempotencyKey key, RequestHash requestHash) {
        var row = tx.dsl()
                .select(IDEMPOTENCY.REQUEST_HASH, IDEMPOTENCY.RESPONSE)
                .from(IDEMPOTENCY)
                .where(IDEMPOTENCY.PLAYER_ID.eq(tx.playerId().value()))
                .and(IDEMPOTENCY.IDEMPOTENCY_KEY.eq(key.value()))
                .fetchOne();
        if (row == null) {
            return Optional.empty();
        }
        if (!requestHash.hex().equals(row.value1())) {
            throw new DomainException(
                    new DomainError.Conflict("Idempotency key was already used for a different request: " + key));
        }
        return Optional.of(row.value2());
    }

    /** Stores the response for {@code key}. Call it in the transaction that did the work. */
    public void store(PlayerTransaction tx, IdempotencyKey key, RequestHash requestHash, String response) {
        tx.dsl()
                .insertInto(IDEMPOTENCY)
                .set(IDEMPOTENCY.PLAYER_ID, tx.playerId().value())
                .set(IDEMPOTENCY.REGION_ID, (short) tx.playerId().region().value())
                .set(IDEMPOTENCY.IDEMPOTENCY_KEY, key.value())
                .set(IDEMPOTENCY.REQUEST_HASH, requestHash.hex())
                .set(IDEMPOTENCY.RESPONSE, response)
                .set(IDEMPOTENCY.CREATED_AT, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .execute();
    }
}
