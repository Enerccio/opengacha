package org.opengacha.server.rewards;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.common.id.Actor;
import org.opengacha.config.CampaignDef;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.VersionedDocument;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.rewards.Campaigns;
import org.opengacha.server.TestcontainersConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Mail, codes, drops and the internal API over HTTP. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class RewardsApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String SERVICE = "quest-server-test-token";
    private static final String CONFIG = """
            currencies: { rewapi_gem: { kind: premium } }
            grant_sources:
              mail: { allowed: [rewapi_gem] }
              promo_code: { allowed: [rewapi_gem] }
              service:quest-server: { allowed: [rewapi_gem], max_per_grant: { rewapi_gem: 100 } }
            drop_types:
              version: 1
              types:
                chest: { on_abandon: auto_collect, abandon_after: 10m, player_claim: true, loot: [{ rewards: [{ currency: rewapi_gem, amount: 7 }] }] }
            mail_campaign: { id: rewapi-mail, title: Sorry, attachments: [{ currency: rewapi_gem, amount: 30 }], claim_window: { until: "2099-01-01T00:00:00Z" } }
            promo_campaign: { id: rewapi-promo, type: shared, code: REWAPI, reward: [{ currency: rewapi_gem, amount: 5 }], valid: { to: "2099-01-01T00:00:00Z" } }
            """;

    @Value("${local.server.port}")
    int port;

    @Autowired
    TransactionRunner transactions;

    @Autowired
    CatalogImport importer;

    @Autowired
    Campaigns campaigns;

    @Autowired
    CatalogDocuments documents;

    private record Response(int status, String raw, JsonNode body) {}

    private Response send(String method, String path, @Nullable String token, @Nullable String json) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json))
                .header("Content-Type", "application/json");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), response.body(), response.body().isEmpty() ? JSON.nullNode() : JSON.readTree(response.body()));
    }

    private long gems(String token) throws Exception {
        return send("GET", "/me/wallet", token, null).body().findValues("amount").stream().mapToLong(JsonNode::asLong).sum();
    }

    @Test
    void rewardsFromEverySource() throws Exception {
        Actor bob = new Actor("bob");
        transactions.inTransaction(dsl -> importer.importConfig(dsl, ConfigLoader.load(new ConfigSource("rewapi.yaml", CONFIG)), new Actor("alice")));
        transactions.inTransaction(dsl -> {
            documents.approve(dsl, VersionedDocument.Kind.DROP_TYPES, 1, bob);
            documents.publish(dsl, VersionedDocument.Kind.DROP_TYPES, 1, bob);
            campaigns.approve(dsl, CampaignDef.Kind.MAIL, "rewapi-mail", bob);
            campaigns.publish(dsl, CampaignDef.Kind.MAIL, "rewapi-mail", bob);
            campaigns.approve(dsl, CampaignDef.Kind.PROMO_CODE, "rewapi-promo", bob);
            campaigns.publish(dsl, CampaignDef.Kind.PROMO_CODE, "rewapi-promo", bob);
            return null;
        });
        String login = "{\"provider\": \"dev\", \"credential\": \"rewards-" + System.nanoTime() + "\", \"region\": \"asia\"}";
        Response created = send("POST", "/accounts", null, login);
        String token = created.body().get("token").asString();
        String player = created.body().get("account").get("player_id").asString();

        // mail
        JsonNode mail = send("GET", "/me/mail", token, null).body().get("mail");
        assertThat(mail.get(0).get("mail_id").asString()).isEqualTo("rewapi-mail");
        assertThat(mail.get(0).get("attachments").toString()).isEqualTo("[{\"currency\":\"rewapi_gem\",\"amount\":30}]");
        assertThat(send("POST", "/me/mail/rewapi-mail/claim", token, null).body().has("claimed_at")).isTrue();
        assertThat(send("POST", "/me/mail/rewapi-mail/claim", token, null).status()).isEqualTo(200);
        assertThat(gems(token)).isEqualTo(30);

        // codes: a retry with the same key is the same answer
        String redeem = "{\"code\": \"rew-api\", \"idempotency_key\": \"r1\"}";
        Response redeemed = send("POST", "/promo/redeem", token, redeem);
        assertThat(redeemed.status()).as(redeemed.raw()).isEqualTo(200);
        assertThat(send("POST", "/promo/redeem", token, redeem).raw()).isEqualTo(redeemed.raw());
        assertThat(send("POST", "/promo/redeem", token, "{\"code\": \"REWAPI\", \"idempotency_key\": \"r2\"}").status()).isEqualTo(409);
        assertThat(gems(token)).isEqualTo(35);

        // the internal API: its own tokens, its own source, its own limits
        String grant = "{\"player_id\": \"" + player + "\", \"source_ref\": \"quest-1\", \"items\": [{\"currency\": \"rewapi_gem\", \"amount\": 10}]}";
        assertThat(send("POST", "/internal/grants", null, grant).status()).isEqualTo(401);
        assertThat(send("POST", "/internal/grants", token, grant).status()).as("a player").isEqualTo(401);
        assertThat(send("GET", "/me/wallet", SERVICE, null).status()).as("a service is no player").isEqualTo(401);
        assertThat(send("POST", "/internal/grants", SERVICE, grant).body().get("replayed").asBoolean()).isFalse();
        assertThat(send("POST", "/internal/grants", SERVICE, grant).body().get("replayed").asBoolean()).isTrue();
        assertThat(send("POST", "/internal/grants", SERVICE, grant.replace("quest-1", "quest-2").replace("10}", "101}")).status()).isEqualTo(403);
        assertThat(send("POST", "/internal/grants", SERVICE, grant.replace("\"items\"", "\"source\": \"mail\", \"items\"")).status()).isEqualTo(403);
        assertThat(send("POST", "/internal/grants", SERVICE, grant.replace("quest-1", "mail:1")).status()).isEqualTo(400);
        assertThat(send("POST", "/internal/grants", SERVICE, grant.replace("\"source_ref\": \"quest-1\", ", "")).status()).isEqualTo(400);
        assertThat(gems(token)).isEqualTo(45);
        Response sent = send("POST", "/internal/mail", SERVICE, grant.replace("\"items\"", "\"title\": \"Well done\", \"items\""));
        assertThat(sent.status()).as(sent.raw()).isEqualTo(200);
        assertThat(send("POST", "/me/mail/" + sent.body().get("mail_id").asString() + "/claim", token, null).status()).isEqualTo(200);
        assertThat(gems(token)).isEqualTo(55);

        // chests: picked up, and recovered at the next login
        String chest = "{\"player_id\": \"" + player + "\", \"source_ref\": \"chest-1\", \"type\": \"chest\"}";
        JsonNode opened = send("POST", "/internal/drops", SERVICE, chest).body();
        assertThat(opened.get("state").asString()).isEqualTo("open");
        assertThat(send("GET", "/me/drops", token, null).body().get("drops").size()).isEqualTo(1);
        assertThat(send("POST", "/me/drops/" + opened.get("drop_id").asString() + "/claim", token, null).body().get("state").asString()).isEqualTo("claimed");
        assertThat(gems(token)).isEqualTo(62);
        send("POST", "/internal/drops", SERVICE, chest.replace("chest-1", "chest-2"));
        send("POST", "/sessions", null, login);
        assertThat(gems(token)).isEqualTo(69);
        assertThat(send("GET", "/internal/drops?player_id=" + player, SERVICE, null).body().get("drops").size()).isZero();

        // guessing: three wrong codes, then not even the right one
        for (int i = 0; i < 3; i++) {
            assertThat(send("POST", "/promo/redeem", token, "{\"code\": \"WRONG" + i + "\", \"idempotency_key\": \"w" + i + "\"}").status()).isEqualTo(404);
        }
        Response limited = send("POST", "/promo/redeem", token, redeem);
        assertThat(limited.status()).isEqualTo(429);
        assertThat(limited.body().get("code").asString()).isEqualTo("rate_limited");
        assertThat(limited.body().get("retry_after_seconds").asLong()).isBetween(1L, 900L);
    }
}
