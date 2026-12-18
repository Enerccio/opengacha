package org.opengacha.server;

import static org.assertj.core.api.Assertions.assertThat;

import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OpenGachaApplicationTests {

    @Autowired
    DSLContext dsl;

    @Autowired
    RedisConnectionFactory redis;

    @Test
    void contextLoadsAndReachesPostgres() {
        assertThat(dsl.fetchValue("select 1")).isEqualTo(1);
    }

    @Test
    void reachesValkey() {
        try (var connection = redis.getConnection()) {
            assertThat(connection.ping()).isEqualTo("PONG");
        }
    }
}
