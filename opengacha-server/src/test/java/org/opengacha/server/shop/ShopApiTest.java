package org.opengacha.server.shop;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.catalog.ShopVersions;
import org.opengacha.catalog.VersionState;
import org.opengacha.common.id.Actor;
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

/** The shop API end to end, on a small shop of its own. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class ShopApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static final String CONFIG = """
            currencies:
              shopapi_coin:   { kind: standard }
              shopapi_ticket: { kind: token }
            categories:
              shopapi_unit: { acquisition: { ref: shopapi_acq } }
            items:
              shopapi_hero: { category: shopapi_unit, rarity: 5 }
            acquisition_rules:
              shopapi_acq:
                version: 1
                by_rarity:
                  5: { max_copies: 1, on_maxed: { grant: { currency: shopapi_coin, amount: 5 } } }
            ---
            shop:
              id: shopapi_shop
              version: 1
              offers:
                - id: hero
                  item: shopapi_hero
                  price: { currency: shopapi_coin, amount: 50 }
                  limit: { per_player: 1 }
                - id: tickets
                  grant: { currency: shopapi_ticket, amount: 2 }
                  price: { currency: shopapi_coin, amount: 10 }
            """;

    @Value("${local.server.port}")
    int port;

    @Autowired
    TransactionRunner transactions;

    @Autowired
    CatalogImport importer;

    @Autowired
    ShopVersions versions;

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
        transactions.inTransaction(dsl -> importer.importConfig(dsl,
                ConfigLoader.load(List.of(new ConfigSource("shopapi.yaml", CONFIG))), new Actor("alice")));
        transactions.inTransaction(dsl -> {
            VersionRef shop = new VersionRef("shopapi_shop", 1);
            if (versions.state(dsl, shop) != VersionState.PUBLISHED) {
                versions.approve(dsl, shop, new Actor("bob"));
                versions.publish(dsl, shop, new Actor("bob"));
            }
            return null;
        });
    }

    @Test
    void offersPurchasesAndHistory() throws Exception {
        publish();
        Response created = send("POST", "/accounts", null, """
                {"provider": "dev", "credential": "shop-%d", "region": "asia"}
                """.formatted(System.nanoTime()));
        String token = created.body().get("token").asString();
        PlayerId player = new PlayerId(Long.parseLong(created.body().get("account").get("player_id").asString()));
        transactions.inPlayerTransaction(player, tx -> wallet.grant(tx,
                Grant.free(new CurrencyId("shopapi_coin"), 70, SourceType.EVENT, new SourceRef("welcome"))));

        JsonNode shop = send("GET", "/shops", token, null).body().get("shops").valueStream()
                .filter(s -> s.get("shop_id").asString().equals("shopapi_shop")).findFirst().orElseThrow();
        JsonNode hero = shop.get("offers").get(0);
        assertThat(hero.get("offer_id").asString()).isEqualTo("hero");
        assertThat(hero.get("goods").get("item").asString()).isEqualTo("shopapi_hero");
        assertThat(hero.get("price").get("amount").asLong()).isEqualTo(50);
        assertThat(hero.get("remaining").asInt()).isEqualTo(1);
        assertThat(hero.get("available").asBoolean()).isTrue();

        String request = """
                {"offer_id": "hero", "idempotency_key": "buy-1"}
                """;
        Response bought = send("POST", "/shops/shopapi_shop/buy", token, request);
        assertThat(bought.status()).as(bought.raw()).isEqualTo(200);
        assertThat(bought.body().get("items").get(0).get("outcome").asString()).isEqualTo("NEW");
        assertThat(bought.body().get("free").asLong()).isEqualTo(50);
        // a retry returns the same response and buys nothing more
        assertThat(send("POST", "/shops/shopapi_shop/buy", token, request).raw()).isEqualTo(bought.raw());

        Response limited = send("POST", "/shops/shopapi_shop/buy", token, """
                {"offer_id": "hero", "idempotency_key": "buy-2"}
                """);
        assertThat(limited.status()).isEqualTo(409);
        Response tickets = send("POST", "/shops/shopapi_shop/buy", token, """
                {"offer_id": "tickets", "quantity": 2, "idempotency_key": "buy-3"}
                """);
        assertThat(tickets.status()).as(tickets.raw()).isEqualTo(200);
        assertThat(tickets.body().get("currency").get("amount").asLong()).isEqualTo(4);
        Response broke = send("POST", "/shops/shopapi_shop/buy", token, """
                {"offer_id": "tickets", "idempotency_key": "buy-4"}
                """);
        assertThat(broke.status()).isEqualTo(422);
        assertThat(send("POST", "/shops/nope/buy", token, """
                {"offer_id": "x", "idempotency_key": "buy-5"}
                """).status()).isEqualTo(404);

        JsonNode history = send("GET", "/me/purchases", token, null).body().get("purchases");
        assertThat(history.size()).isEqualTo(2);
        assertThat(history.get(0).get("offer_id").asString()).isEqualTo("tickets");
        assertThat(send("GET", "/shops", null, null).status()).isEqualTo(401);
    }
}
