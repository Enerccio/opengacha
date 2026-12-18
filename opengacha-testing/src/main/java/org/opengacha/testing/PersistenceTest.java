package org.opengacha.testing;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Marks a test class that needs the database. Every test starts with an empty, fully migrated
 * schema, and no Spring context is involved.
 *
 * <p>Test methods and {@code @BeforeEach}/{@code @AfterEach} methods can take these parameters:
 *
 * <ul>
 *   <li>{@link org.opengacha.persistence.TransactionRunner}: runs transactions as the restricted
 *       application role, like the real server
 *   <li>{@link TestData}: creates regions and players
 *   <li>{@link MutableClock}: the test's clock, starting at {@link MutableClock#DEFAULT_START}
 *       and shared with {@code TestData}; a {@link java.time.Clock} parameter gets the same one
 *   <li>{@link org.jooq.DSLContext}: autocommit access as the schema owner, for checks and setup
 *   <li>{@link PostgresFixture}: everything else, such as the owner's transaction runner
 * </ul>
 *
 * <pre>{@code
 * @PersistenceTest
 * class WalletTest {
 *     @Test
 *     void creditsThePlayer(TransactionRunner runner, TestData data) {
 *         PlayerId player = data.player();
 *         runner.inPlayerTransaction(player, tx -> ...);
 *     }
 * }
 * }</pre>
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@ExtendWith(PersistenceExtension.class)
public @interface PersistenceTest {}
