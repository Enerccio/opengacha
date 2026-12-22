package org.opengacha.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** {@code migrate} needs nothing but the database: no regions, no Valkey, no port. */
class MigrateTest {

    @Test
    void migratesAndEnds() throws Exception {
        assertThat(Migrate.requested(new String[] {})).isFalse();
        assertThat(Migrate.requested(new String[] {"--server.port=0"})).isFalse();
        try (PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"))) {
            postgres.start();
            assertThatThrownBy(() -> Migrate.requested(arguments(postgres, "wrong"))).isInstanceOf(Exception.class);

            assertThat(Migrate.requested(arguments(postgres, postgres.getPassword()))).isTrue();
            assertThat(Migrate.requested(arguments(postgres, postgres.getPassword()))).as("again, with nothing to do").isTrue();

            try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                    var result = connection.createStatement().executeQuery("select count(*) from ledger")) {
                assertThat(result.next()).isTrue();
            }
        }
    }

    private static String[] arguments(PostgreSQLContainer postgres, String password) {
        return new String[] {"migrate", "--spring.datasource.url=" + postgres.getJdbcUrl(), "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + password, "--spring.flyway.enabled=false"};
    }
}
