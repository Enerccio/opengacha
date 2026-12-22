package org.opengacha.server.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.opengacha.account.AccountAdministration;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.payments.RefundPolicy;
import org.opengacha.payments.Refunds;
import org.opengacha.payments.store.StoreNotification;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.TestcontainersConfiguration;
import org.opengacha.wallet.DebtBlock;
import org.opengacha.wallet.LotKind;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Spend;
import org.opengacha.wallet.Wallet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Buying, refunding and disabling end to end, with the fake stores. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class PaymentsApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final CurrencyId GEM = new CurrencyId("payapi_gem");

    @Value("${local.server.port}")
    int port;

    @Autowired
    TransactionRunner transactions;

    @Autowired
    CatalogImport importer;

    @Autowired
    Wallet wallet;

    @Autowired
    Refunds refunds;

    @Autowired
    AccountAdministration administration;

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

    private static String receipt(String transaction) {
        return JSON.writeValueAsString(Map.of("receipt", JSON.writeValueAsString(Map.of("transaction_id", transaction,
                "product", "payapi_100", "at", "2026-12-01T00:00:00Z"))));
    }

    @Test
    void buyRefundPayBackAndDisable() throws Exception {
        transactions.inTransaction(dsl -> importer.importConfig(dsl, ConfigLoader.load(List.of(new ConfigSource("payapi.yaml", """
                currencies: { payapi_gem: { kind: premium } }
                store_products:
                  version: 1
                  products: { payapi_100: { store_ids: { web: payapi_100 }, grants: { payapi_gem_paid: 100 } } }
                """))), new Actor("alice")));
        String unique = Long.toString(System.nanoTime());
        String login = "{\"provider\": \"dev\", \"credential\": \"pay-" + unique + "\", \"region\": \"asia\"}";
        Response created = send("POST", "/accounts", null, login);
        String token = created.body().get("token").asString();
        PlayerId player = new PlayerId(Long.parseLong(created.body().get("account").get("player_id").asString()));

        Response bought = send("POST", "/payments/web/receipts", token, receipt(unique));
        assertThat(bought.status()).as(bought.raw()).isEqualTo(200);
        assertThat(bought.body().get("grants").get(0).get("amount").asLong()).isEqualTo(100);
        assertThat(send("POST", "/payments/web/receipts", token, receipt(unique)).body().get("replayed").asBoolean()).isTrue();
        assertThat(send("POST", "/payments/web/receipts", null, receipt(unique)).status()).isEqualTo(401);
        assertThat(send("POST", "/payments/steam/receipts", token, receipt(unique)).status()).isEqualTo(404);
        assertThat(send("POST", "/payments/web/receipts", token, "{\"receipt\": \"x\"}").status()).isEqualTo(400);
        assertThat(send("GET", "/me/debt", token, null).body().get("debts").size()).isZero();

        transactions.inPlayerTransaction(player, tx -> wallet.spend(tx, Spend.of(GEM, 80, SourceType.PULL, new SourceRef("p"))));
        Response refunded = send("POST", "/payments/web/notifications", null, """
                {"type": "refund", "id": "n-%s", "transaction_id": "%s", "at": "2026-12-02T00:00:00Z"}
                """.formatted(unique, unique));
        assertThat(refunded.status()).as(refunded.raw()).isEqualTo(204);
        assertThat(send("POST", "/payments/web/notifications", null, "x".repeat(PaymentsController.MAX_BODY + 1)).status()).isEqualTo(400);
        refunds.processDue(10, (event, failure) -> {
            throw failure;
        });

        JsonNode debt = send("GET", "/me/debt", token, null).body();
        assertThat(debt.get("debts").get(0).get("owed").asLong()).isEqualTo(80);
        assertThat(debt.get("blocked").get(0).asString()).isEqualTo("pull");
        assertThat(send("GET", "/me/wallet", token, null).body().get("balances").get(0).get("debt").asLong()).isEqualTo(80);
        assertThat(send("POST", "/payments/web/receipts", token, receipt(unique + "b")).body().get("grants").get(0).get("debt_paid").asLong())
                .isEqualTo(80);

        // disabling works at once, on the session the player already has
        transactions.inPlayerTransaction(player, tx -> administration.disable(tx, new Actor("alice"), "test"));
        Response disabled = send("GET", "/me", token, null);
        assertThat(disabled.status()).isEqualTo(403);
        assertThat(disabled.body().get("code").asString()).isEqualTo("account_disabled");
        assertThat(send("POST", "/sessions", null, login).body().get("code").asString()).isEqualTo("account_disabled");
        assertThat(send("POST", "/payments/web/receipts", token, receipt(unique + "c")).status()).as("money already paid").isEqualTo(200);
        transactions.inPlayerTransaction(player, tx -> administration.enable(tx, new Actor("alice"), "test"));
        assertThat(send("GET", "/me", token, null).status()).isEqualTo(200);
    }

    @Autowired
    org.opengacha.catalog.CatalogDocuments documents;

    @Autowired
    org.opengacha.catalog.ShopVersions shops;

    @Test
    void pricesInMoneyAndWhatAMinorMayDo() throws Exception {
        Actor bob = new Actor("bob");
        transactions.inTransaction(dsl -> importer.importConfig(dsl, ConfigLoader.load(List.of(new ConfigSource("payapi2.yaml", """
                currencies: { payapi_gem: { kind: premium }, payapi_ticket: { kind: token } }
                store_products:
                  version: 1
                  products: { payapi_100: { store_ids: { web: payapi_100 }, grants: { payapi_gem_paid: 100 } } }
                price_catalog:
                  version: 1
                  default_currency: EUR
                  packs: { payapi_100: { prices: { web: { EUR: 199, USD: 249 } } } }
                jurisdiction_policies:
                  version: 1
                  policies:
                    EU: { show_money_estimate: required, minors: { paid_currency: disabled, paid_random_rewards: disabled } }
                    BR: { show_money_estimate: off, opt_out_paid_random_rewards: false }
                shop:
                  id: payapi_shop
                  version: 1
                  offers: [{ id: ticket, grant: { currency: payapi_ticket, amount: 1 }, price: { currency: payapi_gem, amount: 50 } }]
                """))), new Actor("alice")));
        transactions.inTransaction(dsl -> {
            for (var kind : List.of(org.opengacha.config.VersionedDocument.Kind.PRICE_CATALOG,
                    org.opengacha.config.VersionedDocument.Kind.JURISDICTION_POLICIES)) {
                documents.approve(dsl, kind, 1, bob);
                documents.publish(dsl, kind, 1, bob);
            }
            var shop = new org.opengacha.config.VersionRef("payapi_shop", 1);
            shops.approve(dsl, shop, bob);
            shops.publish(dsl, shop, bob);
            return null;
        });

        String german = account("DE");
        JsonNode estimate = offer(german).get("price").get("money_estimate");
        assertThat(estimate.get("amount_minor").asLong()).as("99.5, half up").isEqualTo(100);
        assertThat(estimate.get("currency").asString()).isEqualTo("EUR");
        assertThat(estimate.get("approximate").asBoolean()).isTrue();
        assertThat(estimate.get("method").asString()).isEqualTo("no_discount");
        assertThat(estimate.get("price_catalog_version").asInt()).isEqualTo(1);
        send("PATCH", "/me", german, "{\"store_country\": \"US\"}");
        assertThat(offer(german).get("price").get("money_estimate").get("currency").asString()).isEqualTo("USD");

        JsonNode products = send("GET", "/payments/web/products", german, null).body();
        assertThat(products.get("can_buy").asBoolean()).isTrue();
        assertThat(products.get("products").get(0).get("prices").get(0).get("amount_minor").asLong()).isEqualTo(199);
        send("PATCH", "/me", german, "{\"age_status\": \"minor\"}");
        assertThat(send("GET", "/payments/web/products", german, null).body().get("can_buy").asBoolean()).isFalse();
        send("POST", "/payments/web/receipts", german, receipt("minor-" + System.nanoTime()));
        Response refused = send("POST", "/shops/payapi_shop/buy", german, "{\"offer_id\": \"ticket\", \"idempotency_key\": \"m1\"}");
        assertThat(refused.status()).as(refused.raw()).isEqualTo(403);
        assertThat(refused.body().get("code").asString()).isEqualTo("restricted_by_policy");
        assertThat(refused.body().get("rule").asString()).isEqualTo("paid_random_rewards");

        String brazilian = account("BR");
        assertThat(offer(brazilian).get("price").has("money_estimate")).isFalse();
        assertThat(send("PATCH", "/me/policy", brazilian, "{\"paid_random_rewards\": false}").status()).isEqualTo(403);

        String other = account("US");
        JsonNode policy = send("PATCH", "/me/policy", other, "{\"paid_random_rewards\": false}").body();
        assertThat(policy.get("opted_out").asBoolean()).isTrue();
        assertThat(policy.get("paid_random_rewards").asBoolean()).isFalse();
        assertThat(send("GET", "/me/policy", other, null).body()).isEqualTo(policy);
    }

    private String account(String jurisdiction) throws Exception {
        return send("POST", "/accounts", null, "{\"provider\": \"dev\", \"credential\": \"price-" + System.nanoTime()
                + "\", \"region\": \"asia\", \"jurisdiction\": \"" + jurisdiction + "\"}").body().get("token").asString();
    }

    private JsonNode offer(String token) throws Exception {
        return send("GET", "/shops", token, null).body().get("shops").valueStream()
                .filter(shop -> shop.get("shop_id").asString().equals("payapi_shop")).findFirst().orElseThrow().get("offers").get(0);
    }

    @Test
    void thePolicyBindsAsDocumented() {
        assertThat(bind(Map.of("opengacha.payments.fake-stores", "false")).policy()).isEqualTo(RefundPolicy.DEFAULT);

        RefundPolicy policy = bind(Map.of(
                "opengacha.payments.refund-policy.mode", "flag_only",
                "opengacha.payments.refund-policy.block-while-negative", "pull,spend_premium",
                "opengacha.payments.refund-policy.debt-covered-by", "paid",
                "opengacha.payments.refund-policy.grace-period", "30d",
                "opengacha.payments.refund-policy.repeat.threshold", "3",
                "opengacha.payments.refund-policy.repeat.window", "365d",
                "opengacha.payments.refund-policy.repeat.counts", "chargeback",
                "opengacha.payments.refund-policy.repeat.action", "disable_account")).policy();
        assertThat(policy.mode()).isEqualTo(RefundPolicy.Mode.FLAG_ONLY);
        assertThat(policy.debt().blocks()).isEqualTo(Set.of(DebtBlock.PULL, DebtBlock.SPEND_PREMIUM));
        assertThat(policy.debt().coveredBy()).isEqualTo(Set.of(LotKind.PAID));
        assertThat(policy.gracePeriod()).isEqualTo(Duration.ofDays(30));
        assertThat(policy.repeatThreshold()).isEqualTo(3);
        assertThat(policy.repeatWindow()).isEqualTo(Duration.ofDays(365));
        assertThat(policy.repeatCounts()).isEqualTo(Set.of(StoreNotification.Kind.CHARGEBACK));
        assertThat(policy.repeatAction()).isEqualTo(RefundPolicy.Action.DISABLE_ACCOUNT);
    }

    private static PaymentsProperties bind(Map<String, String> settings) {
        return new Binder(new MapConfigurationPropertySource(settings)).bind("opengacha.payments", PaymentsProperties.class).get();
    }
}
