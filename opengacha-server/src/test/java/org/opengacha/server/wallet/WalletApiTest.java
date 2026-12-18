package org.opengacha.server.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.opengacha.persistence.jooq.Tables.CURRENCY;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.OffsetDateTime;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.value.Money;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.TestcontainersConfiguration;
import org.opengacha.wallet.Grant;
import org.opengacha.wallet.Platform;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Spend;
import org.opengacha.wallet.Wallet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The wallet API end to end. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class WalletApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final CurrencyId GEMS = new CurrencyId("api_gems");

    @Value("${local.server.port}")
    int port;

    @Autowired
    TransactionRunner transactions;

    @Autowired
    Wallet wallet;

    private JsonNode get(String path, @Nullable String token, int expectedStatus) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(expectedStatus);
        return JSON.readTree(response.body());
    }

    @Test
    void balancesAndHistory() throws Exception {
        HttpResponse<String> created = HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/accounts"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"provider": "dev", "credential": "wallet-%d", "region": "europe"}
                        """.formatted(System.nanoTime())))
                .build(), HttpResponse.BodyHandlers.ofString());
        JsonNode body = JSON.readTree(created.body());
        String token = body.get("token").asString();
        PlayerId player = new PlayerId(Long.parseLong(body.get("account").get("player_id").asString()));
        transactions.inTransaction(dsl -> dsl.insertInto(CURRENCY)
                .set(CURRENCY.CURRENCY_ID, GEMS.value())
                .set(CURRENCY.KIND, "PREMIUM")
                .set(CURRENCY.SCOPE_TYPE, "GLOBAL")
                .set(CURRENCY.SPEND_ORDER, new String[] {"FREE_EXPIRING", "FREE", "PAID"})
                .set(CURRENCY.CREATED_AT, OffsetDateTime.now())
                .set(CURRENCY.UPDATED_AT, OffsetDateTime.now())
                .onConflictDoNothing()
                .execute());

        assertThat(get("/me/wallet", token, 200).get("balances").isEmpty()).isTrue();

        transactions.inPlayerTransaction(player, tx -> {
            wallet.grant(tx, Grant.paid(GEMS, 100, new SourceRef("order-1"), Platform.WEB, Money.of(1, "EUR")));
            wallet.grant(tx, Grant.free(GEMS, 30, SourceType.LOGIN, new SourceRef("day-1"))
                    .expiringAt(java.time.Instant.now().plus(java.time.Duration.ofDays(2))));
            return wallet.spend(tx, Spend.of(GEMS, 10, SourceType.SHOP, new SourceRef("offer-1")));
        });

        JsonNode balance = get("/me/wallet", token, 200).get("balances").get(0);
        assertThat(balance.get("currency").asString()).isEqualTo("api_gems");
        assertThat(balance.get("amount").asLong()).isEqualTo(120);
        assertThat(balance.get("paid").asLong()).isEqualTo(100);
        assertThat(balance.get("free").asLong()).isEqualTo(20);
        assertThat(balance.get("expiring_soon").asLong()).isEqualTo(20);
        assertThat(balance.get("next_expiry").isNull()).isFalse();

        JsonNode entries = get("/me/wallet/history?limit=2", token, 200).get("entries");
        assertThat(entries.size()).isEqualTo(2);
        assertThat(entries.get(0).get("reason").asString()).isEqualTo("SPEND");
        assertThat(entries.get(0).get("delta").asLong()).isEqualTo(-10);
        assertThat(entries.get(0).get("balance_after").asLong()).isEqualTo(120);
        assertThat(entries.get(0).get("source").asString()).isEqualTo("SHOP");

        assertThat(get("/me/wallet/history?limit=0", token, 400).get("code").asString()).isEqualTo("validation_failed");
        assertThat(get("/me/wallet", null, 401).get("code").asString()).isEqualTo("unauthenticated");
    }
}
