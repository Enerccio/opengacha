package org.opengacha.server.gacha;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.catalog.RateTableVersions;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.VersionRef;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.TestcontainersConfiguration;
import org.opengacha.wallet.Grant;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Wallet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The gacha API end to end, on a small banner of its own. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class GachaApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    /** One 5★ at 10 % with hard pity at 10, so a ten-pull always has one. */
    private static final String CONFIG = """
            currencies:
              gacha_gem: { kind: premium }
            categories:
              gacha_unit: { acquisition: { ref: gacha_acq } }
            items:
              gacha_star:   { category: gacha_unit, rarity: 5 }
              gacha_common: { category: gacha_unit, rarity: 3 }
            pools:
              gacha_pool_5: { items: [gacha_star] }
              gacha_pool_3: { items: [gacha_common] }
            pity_pools:
              gacha_pity: { counters: [gacha_since_5] }
            acquisition_rules:
              gacha_acq:
                version: 1
                by_rarity:
                  5: { max_copies: 2 }
                  3: {}
            banner_types:
              gacha_type:
                pity_pool: gacha_pity
                cost: [{ currency: gacha_gem, amount: 10 }]
            ---
            rate_table:
              id: gacha_table
              version: 1
              pity_pool: gacha_pity
              weight_scale: 1_000_000
              tiers:
                - rarity: 5
                  base: 100_000
                  pity: { counter: gacha_since_5, hard: 10 }
                  resets: [gacha_since_5]
                - rarity: 3
                  base: remainder
              distribution:
                5: { strategy: uniform, pool: { ref: gacha_pool_5 } }
                3: { strategy: uniform, pool: { ref: gacha_pool_3 } }
            ---
            banner:
              id: gacha_banner
              base:
                banner_type: gacha_type
                rate_table: { id: gacha_table, version: 1 }
                schedule: { start: "2026-01-01T00:00:00Z", end: "2099-01-01T00:00:00Z" }
            """;

    @Value("${local.server.port}")
    int port;

    @Autowired
    TransactionRunner transactions;

    @Autowired
    CatalogImport importer;

    @Autowired
    RateTableVersions versions;

    @Autowired
    Banners banners;

    @Autowired
    Wallet wallet;

    private record Response(int status, String raw, JsonNode body) {}

    private Response send(String method, String path, @Nullable String token, @Nullable String json) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json))
                .header("Content-Type", "application/json");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), response.body(),
                response.body().isEmpty() ? JSON.nullNode() : JSON.readTree(response.body()));
    }

    private void publish() {
        Actor alice = new Actor("alice");
        Actor bob = new Actor("bob");
        transactions.inTransaction(dsl -> importer.importConfig(dsl, ConfigLoader.load(List.of(new ConfigSource("gacha.yaml", CONFIG))), alice));
        transactions.inTransaction(dsl -> {
            VersionRef table = new VersionRef("gacha_table", 1);
            BannerId banner = new BannerId("gacha_banner");
            if (versions.state(dsl, table) != org.opengacha.catalog.VersionState.PUBLISHED) {
                versions.approve(dsl, table, bob);
                versions.publish(dsl, table, bob, null);
            }
            if (banners.state(dsl, banner) != org.opengacha.catalog.VersionState.PUBLISHED) {
                banners.approve(dsl, banner, bob);
                banners.publish(dsl, banner, bob);
            }
            return null;
        });
    }

    @Test
    void bannersOddsPullsPityAndHistory() throws Exception {
        publish();
        Response created = send("POST", "/accounts", null, """
                {"provider": "dev", "credential": "gacha-%d", "region": "asia"}
                """.formatted(System.nanoTime()));
        String token = created.body().get("token").asString();
        PlayerId player = new PlayerId(Long.parseLong(created.body().get("account").get("player_id").asString()));
        transactions.inPlayerTransaction(player, tx -> wallet.grant(tx,
                Grant.free(new CurrencyId("gacha_gem"), 100, SourceType.EVENT, new SourceRef("welcome"))));

        JsonNode banner = send("GET", "/banners", token, null).body().get("banners").valueStream()
                .filter(b -> b.get("banner_id").asString().equals("gacha_banner")).findFirst().orElseThrow();
        assertThat(banner.get("available").asBoolean()).isTrue();
        assertThat(banner.get("cost").get(0).get("currency").asString()).isEqualTo("gacha_gem");
        assertThat(banner.get("cost").get(0).get("amount").asLong()).isEqualTo(10);
        assertThat(banner.get("pull_counts").toString()).isEqualTo("[1,10]");

        Response rates = send("GET", "/banners/gacha_banner/rates", token, null);
        assertThat(rates.status()).isEqualTo(200);
        assertThat(rates.body().get("rate_table").get("id").asString()).isEqualTo("gacha_table");
        assertThat(rates.body().get("content_hash").asString()).hasSize(64);
        assertThat(rates.body().get("disclosure").isObject()).isTrue();
        assertThat(rates.body().get("markdown").asString()).isNotBlank();

        String request = """
                {"banner_id": "gacha_banner", "count": 10, "idempotency_key": "pull-1"}
                """;
        Response pulled = send("POST", "/gacha/pull", token, request);
        assertThat(pulled.status()).as(pulled.raw()).isEqualTo(200);
        JsonNode pulls = pulled.body().get("pulls");
        assertThat(pulls.size()).isEqualTo(10);
        assertThat(pulls.valueStream().filter(p -> p.get("rarity").asInt() == 5).count()).isPositive();
        assertThat(pulls.get(0).get("outcome").asString()).isEqualTo("NEW");
        assertThat(pulled.body().get("payments").get(0).get("free").asLong()).isEqualTo(100);

        // a retry returns the same response and pulls nothing more
        Response retry = send("POST", "/gacha/pull", token, request);
        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.raw()).isEqualTo(pulled.raw());
        Response reused = send("POST", "/gacha/pull", token, """
                {"banner_id": "gacha_banner", "count": 1, "idempotency_key": "pull-1"}
                """);
        assertThat(reused.status()).isEqualTo(409);
        Response broke = send("POST", "/gacha/pull", token, """
                {"banner_id": "gacha_banner", "count": 1, "idempotency_key": "pull-2"}
                """);
        assertThat(broke.status()).isEqualTo(422);
        assertThat(broke.body().get("code").asString()).isEqualTo("insufficient_funds");
        assertThat(send("POST", "/gacha/pull", token, """
                {"banner_id": "gacha_banner", "count": 1}
                """).body().get("code").asString()).isEqualTo("validation_failed");

        // the counter is the number of pulls since the last 5★; a counter at 0 is not listed
        int since = 0;
        for (JsonNode pull : pulls) {
            since = pull.get("rarity").asInt() == 5 ? 0 : since + 1;
        }
        JsonNode pity = send("GET", "/me/pity", token, null).body().get("pools");
        int expected = since;
        List<Integer> counters = pity.valueStream().filter(p -> p.get("pity_pool").asString().equals("gacha_pity"))
                .map(p -> p.get("counters").get("gacha_since_5").asInt()).toList();
        assertThat(counters).isEqualTo(expected == 0 ? List.of() : List.of(expected));
        JsonNode history = send("GET", "/me/pulls?limit=50", token, null).body().get("pulls");
        assertThat(history.size()).isEqualTo(10);
        assertThat(history.get(0).get("banner_id").asString()).isEqualTo("gacha_banner");
        assertThat(send("GET", "/banners", null, null).status()).isEqualTo(401);
    }
}
