package org.opengacha.testing;

import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.opengacha.persistence.TransactionRunner;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One throwaway Postgres for the whole test run, migrated with the real Flyway migrations.
 *
 * <p>It is set up like production: the schema belongs to an owner role, and the code under test
 * connects as a restricted application role. So a test fails if the code tries something the
 * application role may not do, such as updating an append-only table.
 *
 * <p>The container starts on first use and is removed when the JVM exits. Tests share the
 * database, so they must not run in parallel with each other; call {@link #reset()} (or use
 * {@link PersistenceTest}) to start each test from an empty schema.
 */
public final class PostgresFixture {

    /** Name of the restricted role the code under test connects as. */
    public static final String APP_ROLE = "opengacha_app";

    private static final String APP_PASSWORD = "app-test";
    private static final String IMAGE = "postgres:18";

    private final DataSource ownerDataSource;
    private final DataSource appDataSource;
    private final TransactionRunner owner;
    private final TransactionRunner runner;
    private final DSLContext dsl;

    private PostgresFixture(PostgreSQLContainer postgres) {
        this.ownerDataSource = dataSource(postgres, postgres.getUsername(), postgres.getPassword());
        this.owner = new TransactionRunner(ownerDataSource);
        this.dsl = DSL.using(ownerDataSource, SQLDialect.POSTGRES);

        dsl.execute("create role " + APP_ROLE + " login password '" + APP_PASSWORD + "'");
        Flyway.configure()
                .dataSource(ownerDataSource)
                .placeholders(Map.of("approle", APP_ROLE))
                .load()
                .migrate();

        this.appDataSource = dataSource(postgres, APP_ROLE, APP_PASSWORD);
        this.runner = new TransactionRunner(appDataSource);
    }

    /** The shared fixture, started on first call. */
    public static PostgresFixture shared() {
        return Holder.INSTANCE;
    }

    /** Runs transactions as the restricted application role. Use this for the code under test. */
    public TransactionRunner runner() {
        return runner;
    }

    /** Runs transactions as the schema owner. Use this for test setup the application could not do. */
    public TransactionRunner owner() {
        return owner;
    }

    /**
     * An autocommit jOOQ context connected as the schema owner, for quick checks and setup outside
     * a transaction. Every statement uses its own connection.
     */
    public DSLContext dsl() {
        return dsl;
    }

    /** Connections as the restricted application role. */
    public DataSource dataSource() {
        return appDataSource;
    }

    /** Connections as the schema owner. */
    public DataSource ownerDataSource() {
        return ownerDataSource;
    }

    /** Empties every table, keeping the schema. */
    public void reset() {
        String tables = dsl.fetchOne("""
                        select string_agg(format('%I', tablename), ', ')
                        from pg_tables
                        where schemaname = current_schema() and tablename <> 'flyway_schema_history'
                        """)
                .get(0, String.class);
        if (tables != null) {
            dsl.execute("truncate table " + tables + " restart identity cascade");
        }
    }

    private static DataSource dataSource(PostgreSQLContainer postgres, String user, String password) {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUser(user);
        dataSource.setPassword(password);
        return dataSource;
    }

    private static final class Holder {
        static final PostgresFixture INSTANCE = start();

        @SuppressWarnings("resource") // lives for the whole test run; Testcontainers removes it at JVM exit
        private static PostgresFixture start() {
            PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse(IMAGE));
            postgres.start();
            return new PostgresFixture(postgres);
        }
    }
}
