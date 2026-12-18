package org.opengacha.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.RegionId;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.persistence.region.Region;
import org.opengacha.persistence.region.RegionStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;

/** Starts the whole server against an empty Postgres and Valkey. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class OpenGachaApplicationTests {

    @Autowired
    TransactionRunner transactions;

    @Autowired
    RegionStore regions;

    @Autowired
    RedisConnectionFactory redis;

    @Value("${local.server.port}")
    int port;

    @Test
    void migratesTheDatabase() {
        Integer applied = transactions.inTransaction(
                dsl -> dsl.fetchOne("select count(*) from flyway_schema_history where success")
                        .get(0, Integer.class));

        assertThat(applied).isGreaterThanOrEqualTo(2);
    }

    @Test
    void synchronizesTheConfiguredRegions() {
        List<Region> stored = transactions.inTransaction(regions::findAll);

        assertThat(stored)
                .containsExactly(
                        new Region(new RegionId(1), "europe", ZoneId.of("Europe/Berlin"), LocalTime.of(4, 0)),
                        new Region(new RegionId(2), "asia", ZoneId.of("Asia/Tokyo"), LocalTime.of(5, 0)));
    }

    @Test
    void reachesValkey() {
        try (var connection = redis.getConnection()) {
            assertThat(connection.ping()).isEqualTo("PONG");
        }
    }

    @Test
    void healthEndpointReportsUpAndEchoesTheRequestId() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
                .header("X-Request-Id", "smoke-test-1")
                .build();

        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
        assertThat(response.headers().firstValue("X-Request-Id")).contains("smoke-test-1");
    }
}
