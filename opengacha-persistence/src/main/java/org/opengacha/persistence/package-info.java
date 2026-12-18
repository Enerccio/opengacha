/**
 * Database infrastructure: explicit transactions with per-player locking, the idempotency store,
 * Flyway migrations and the generated jOOQ classes.
 *
 * <p>Rules for every module that touches the database:
 *
 * <ul>
 *   <li>All work runs inside {@link org.opengacha.persistence.TransactionRunner}. There are no
 *       nested transactions and no autocommit.
 *   <li>Anything that reads or writes one player's data runs in a
 *       {@link org.opengacha.persistence.PlayerTransaction}, which holds the lock on that player's
 *       row. This serializes all work per player.
 *   <li>Timestamps come from the application {@link java.time.Clock}, never from the database.
 *   <li>The schema changes only through Flyway migrations in {@code db/migration}; the jOOQ
 *       classes in {@code org.opengacha.persistence.jooq} are generated from them and committed.
 * </ul>
 */
@NullMarked
package org.opengacha.persistence;

import org.jspecify.annotations.NullMarked;
