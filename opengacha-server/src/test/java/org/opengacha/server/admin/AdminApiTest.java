package org.opengacha.server.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.opengacha.server.TestcontainersConfiguration;
import org.opengacha.server.events.EventDelivery;
import org.opengacha.server.monitoring.Monitoring;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The admin API over HTTP: who may do what, a catalog from import to pause, and grants with a second person. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class AdminApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String ALICE = "alice-admin-test-token";
    private static final String BOB = "bob-admin-test-token";
    private static final String SAM = "sam-support-test-token";
    private static final String VIC = "vic-viewer-test-token";
    private static final String CONFIG = """
            currencies: { admin_gem: { kind: premium } }
            grant_sources:
              admin_grant: { allowed: [admin_gem], requires: [reason] }
              mail: { allowed: [admin_gem] }
              promo_code: { allowed: [admin_gem] }
            categories: { admin_unit: { acquisition: { ref: admin_acq } } }
            items: { admin_hero: { category: admin_unit, rarity: 5 } }
            pools: { admin_p5: { items: [admin_hero] } }
            pity_pools: { admin_pity: { counters: [] } }
            acquisition_rules: { admin_acq: { version: 1, by_rarity: { 5: {} } } }
            banner_types: { admin_type: { pity_pool: admin_pity, cost: [{ currency: admin_gem, amount: 1 }] } }
            ---
            rate_table:
              id: admin_table
              version: 1
              pity_pool: admin_pity
              weight_scale: 1_000_000
              tiers: [{ rarity: 5, base: remainder }]
              distribution: { 5: { strategy: uniform, pool: { ref: admin_p5 } } }
            ---
            banner:
              id: admin_banner
              base:
                banner_type: admin_type
                rate_table: { id: admin_table, version: 1 }
                schedule: { start: "2026-01-01T00:00:00Z", end: "2099-01-01T00:00:00Z" }
            ---
            promo_campaign: { id: admin-promo, type: unique, codes: 5, reward: [{ currency: admin_gem, amount: 5 }], valid: { to: "2099-01-01T00:00:00Z" } }
            """;

    @Value("${local.server.port}")
    int port;

    @Autowired
    Monitoring monitoring;

    @Autowired
    EventDelivery delivery;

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

    private JsonNode ok(String method, String path, String token, @Nullable String json) throws Exception {
        Response response = send(method, path, token, json);
        assertThat(response.status()).as(response.raw()).isEqualTo(200);
        return response.body();
    }

    private int status(String method, String path, @Nullable String token, @Nullable String json) throws Exception {
        return send(method, path, token, json).status();
    }

    @Test
    void operatingTheGame() throws Exception {
        // the catalog, by two people
        String bundle = JSON.writeValueAsString(Map.of("files", List.of(Map.of("name", "admin.yaml", "content", CONFIG))));
        assertThat(status("POST", "/admin/catalog/import", SAM, bundle)).isEqualTo(403);
        assertThat(ok("POST", "/admin/catalog/import", ALICE, bundle).get("created").toString()).contains("rate table admin_table v1");
        Response broken = send("POST", "/admin/catalog/import", ALICE, bundle.replace("weight_scale", "wait_scale"));
        assertThat(broken.status()).isEqualTo(400);
        assertThat(broken.body().get("detail").asString()).contains("wait_scale");
        String table = "{\"id\": \"admin_table\", \"version\": 1}";
        assertThat(status("POST", "/admin/catalog/rate_table/approve", ALICE, table)).as("her own import").isEqualTo(403);
        assertThat(ok("POST", "/admin/catalog/rate_table/approve", BOB, table).get("state").asString()).isEqualTo("approved");
        assertThat(ok("POST", "/admin/catalog/rate_table/publish", BOB, table).get("published_by").asString()).isEqualTo("bob");
        ok("POST", "/admin/catalog/banner/approve", BOB, "{\"id\": \"admin_banner\"}");
        ok("POST", "/admin/catalog/banner/publish", BOB, "{\"id\": \"admin_banner\"}");
        assertThat(ok("GET", "/admin/catalog/banner", VIC, null).toString()).contains("admin_banner");
        assertThat(ok("POST", "/admin/banners/admin_banner/pause", ALICE, "{\"region\": \"asia\", \"reason\": \"wrong art\"}").toString())
                .contains("\"region\":\"asia\",\"status\":\"live\",\"paused\":true").contains("\"region\":\"europe\",\"status\":\"live\",\"paused\":false");
        assertThat(status("POST", "/admin/banners/admin_banner/pause", ALICE, "{\"region\": \"atlantis\", \"reason\": \"x\"}")).isEqualTo(404);
        assertThat(status("GET", "/admin/catalog/nonsense", VIC, null)).isEqualTo(400);

        // other rates for the published banner, again by two people
        String rates = "{\"region\": \"europe\", \"rate_table\": \"admin_table\", \"version\": 1, \"reason\": \"back to v1\"}";
        assertThat(status("POST", "/admin/banners/admin_banner/rates", SAM, rates)).isEqualTo(403);
        assertThat(status("POST", "/admin/banners/admin_banner/rates", ALICE, rates.replace(": 1", ": 9"))).as("no such version").isIn(404, 409);
        String change = ok("POST", "/admin/banners/admin_banner/rates", ALICE, rates).get("rate_change_id").asString();
        assertThat(ok("GET", "/admin/rate-changes", VIC, null).toString()).contains(change);
        assertThat(status("POST", "/admin/rate-changes/" + change + "/approve", ALICE, null)).as("her own").isEqualTo(403);
        assertThat(ok("POST", "/admin/rate-changes/" + change + "/approve", BOB, null).get("state").asString()).isEqualTo("approved");
        assertThat(status("POST", "/admin/rate-changes/" + change + "/reject", BOB, null)).as("decided").isEqualTo(409);

        // campaigns
        ok("POST", "/admin/campaigns/promo_code/admin-promo/approve", BOB, null);
        ok("POST", "/admin/campaigns/promo_code/admin-promo/publish", BOB, null);
        assertThat(ok("POST", "/admin/campaigns/promo_code/admin-promo/codes", BOB, "{\"count\": 2}").get("codes").size()).isEqualTo(2);
        assertThat(status("POST", "/admin/campaigns/promo_code/admin-promo/cancel", BOB, null)).as("no reason").isEqualTo(400);
        assertThat(ok("POST", "/admin/campaigns/promo_code/admin-promo/cancel", BOB, "{\"reason\": \"leaked\"}").get("state").asString())
                .isEqualTo("cancelled");

        // a player
        JsonNode created = send("POST", "/accounts", null,
                "{\"provider\": \"dev\", \"credential\": \"admin-" + System.nanoTime() + "\", \"region\": \"europe\"}").body();
        String session = created.get("token").asString();
        String id = created.get("account").get("player_id").asString();
        String path = "/admin/players/" + id;
        assertThat(status("GET", path, null, null)).isEqualTo(401);
        assertThat(status("GET", path, session, null)).as("a player").isEqualTo(401);
        assertThat(status("GET", path, "quest-server-test-token", null)).as("a service").isEqualTo(401);
        assertThat(status("GET", "/me/wallet", ALICE, null)).as("an admin is no player").isEqualTo(401);
        assertThat(status("GET", "/admin/players/1", VIC, null)).isIn(400, 404);
        assertThat(ok("GET", "/admin/players?q=" + id, VIC, null).get("players").size()).isEqualTo(1);

        // grants: alone up to the role's limit, with a second person beyond it
        String grant = "{\"source_ref\": \"case-1\", \"items\": [{\"currency\": \"admin_gem\", \"amount\": 60}], \"reason\": \"lost items\"}";
        assertThat(status("POST", path + "/grants", VIC, grant)).isEqualTo(403);
        assertThat(ok("POST", path + "/grants", SAM, grant).get("replayed").asBoolean()).isFalse();
        assertThat(ok("POST", path + "/grants", SAM, grant).get("replayed").asBoolean()).isTrue();
        String more = grant.replace("case-1", "case-2");
        assertThat(status("POST", path + "/grants", SAM, more)).isEqualTo(403);
        String proposal = ok("POST", path + "/grants", SAM, more.replace("\"reason\"", "\"propose\": true, \"reason\"")).get("proposal_id").asString();
        assertThat(ok("GET", "/admin/proposals", VIC, null).toString()).contains(proposal);
        assertThat(status("POST", "/admin/proposals/" + proposal + "/approve", SAM, null)).isEqualTo(403);
        assertThat(ok("POST", "/admin/proposals/" + proposal + "/approve", ALICE, null).get("state").asString()).isEqualTo("approved");
        assertThat(ok("GET", path, VIC, null).get("balances").get(0).get("amount").asLong()).isEqualTo(120);
        String mine = ok("POST", path + "/mail", ALICE, "{\"title\": \"Hi\", \"propose\": true, \"items\": [{\"currency\": \"admin_gem\", \"amount\": 1}]}")
                .get("proposal_id").asString();
        assertThat(status("POST", "/admin/proposals/" + mine + "/reject", SAM, null)).as("not his").isEqualTo(403);
        ok("POST", "/admin/proposals/" + mine + "/reject", ALICE, "{\"reason\": \"never mind\"}");
        ok("POST", path + "/mail", SAM, "{\"source_ref\": \"m1\", \"title\": \"Sorry\"}");

        // the account and its history
        assertThat(status("POST", path + "/account", SAM, "{\"disabled\": true}")).as("no reason").isEqualTo(400);
        JsonNode changed = ok("POST", path + "/account", SAM, "{\"disabled\": true, \"account_class\": \"tester\", \"reason\": \"test account\"}");
        assertThat(changed.get("account_class").asString()).isEqualTo("tester");
        assertThat(changed.has("disabled_at")).isTrue();
        assertThat(status("GET", "/me/wallet", session, null)).isEqualTo(403);
        for (String part : List.of("ledger", "items", "pulls", "purchases", "store_purchases", "mail", "drops", "account_changes")) {
            assertThat(ok("GET", path + "/" + part, VIC, null).has("entries")).as(part).isTrue();
        }
        assertThat(ok("GET", path + "/ledger", VIC, null).get("entries").size()).isEqualTo(2);
        assertThat(ok("GET", path + "/mail", VIC, null).toString()).contains("Sorry");

        // everything is on record
        JsonNode events = ok("GET", "/admin/events?audit=true&player_id=" + id, VIC, null).get("events");
        assertThat(events.findValuesAsString("type")).contains("account_changed", "grant_made", "grant_proposal_changed");
        assertThat(events.findValuesAsString("actor")).contains("sam", "alice");
        assertThat(ok("GET", "/admin/events?actor=bob&type=catalog_changed&limit=1", VIC, null).get("events").size()).isEqualTo(1);

        JsonNode me = ok("GET", "/admin/me", SAM, null);
        assertThat(me.toString()).isEqualTo("{\"name\":\"sam\",\"roles\":[\"support\"],\"daily_limits\":{\"admin_gem\":100}}");

        // metrics, for admins only
        delivery.sequence();
        delivery.deliver();
        delivery.purge();
        monitoring.measure();
        monitoring.checkRates();
        monitoring.reconcile();
        assertThat(status("GET", "/actuator/health", null, null)).isEqualTo(200);
        assertThat(status("GET", "/actuator/metrics", session, null)).isEqualTo(401);
        assertThat(ok("GET", "/actuator/metrics/opengacha.events?tag=type:grant_made", VIC, null).get("measurements").get(0).get("value").asDouble())
                .isGreaterThanOrEqualTo(2);
        ok("GET", "/actuator/metrics/opengacha.overdue?tag=work:refunds", VIC, null);
        ok("GET", "/actuator/metrics/opengacha.reconciliation.mismatches", VIC, null);
        assertThat(ok("GET", "/admin/rates", VIC, null).has("rates")).isTrue();
        assertThat(ok("GET", "/admin/events/sinks", VIC, null).has("sinks")).isTrue();
    }
}
