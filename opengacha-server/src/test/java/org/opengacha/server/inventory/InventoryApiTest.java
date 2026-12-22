package org.opengacha.server.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULE;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION_RULES_VERSION;
import static org.opengacha.persistence.jooq.Tables.CATEGORY;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE;
import static org.opengacha.persistence.jooq.Tables.GRANT_SOURCE_RULE;
import static org.opengacha.persistence.jooq.Tables.ITEM;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.rewards.GrantLine;
import org.opengacha.rewards.GrantRequest;
import org.opengacha.rewards.Grants;
import org.opengacha.server.TestcontainersConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The inventory API end to end, with items given through the grant path. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class InventoryApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    int port;

    @Autowired
    TransactionRunner transactions;

    @Autowired
    Grants grants;

    private void catalog() {
        OffsetDateTime now = OffsetDateTime.now();
        transactions.inTransaction(dsl -> {
            dsl.insertInto(ACQUISITION_RULES_VERSION)
                    .set(ACQUISITION_RULES_VERSION.RULES_ID, "api_acq")
                    .set(ACQUISITION_RULES_VERSION.VERSION, 1)
                    .set(ACQUISITION_RULES_VERSION.CONTENT_HASH, "a".repeat(64))
                    .set(ACQUISITION_RULES_VERSION.CREATED_AT, now)
                    .set(ACQUISITION_RULES_VERSION.CREATED_BY, "test")
                    .onConflictDoNothing().execute();
            dsl.insertInto(ACQUISITION_RULE)
                    .set(ACQUISITION_RULE.RULES_ID, "api_acq")
                    .set(ACQUISITION_RULE.VERSION, 1)
                    .set(ACQUISITION_RULE.SUBJECT, "rarity:4")
                    .onConflictDoNothing().execute();
            dsl.insertInto(CATEGORY)
                    .set(CATEGORY.CATEGORY_ID, "api_character")
                    .set(CATEGORY.ACQUISITION, "api_acq")
                    .set(CATEGORY.CREATED_AT, now).set(CATEGORY.UPDATED_AT, now)
                    .onConflictDoNothing().execute();
            dsl.insertInto(ITEM)
                    .set(ITEM.ITEM_ID, "api_hero")
                    .set(ITEM.CATEGORY_ID, "api_character")
                    .set(ITEM.RARITY, (short) 4)
                    .set(ITEM.TAGS, new String[0])
                    .set(ITEM.CREATED_AT, now).set(ITEM.UPDATED_AT, now)
                    .onConflictDoNothing().execute();
            dsl.insertInto(GRANT_SOURCE)
                    .set(GRANT_SOURCE.SOURCE_ID, "mail:inventory-api")
                    .set(GRANT_SOURCE.REQUIRES, new String[0])
                    .set(GRANT_SOURCE.POLICY, "test")
                    .set(GRANT_SOURCE.CREATED_AT, now).set(GRANT_SOURCE.UPDATED_AT, now)
                    .onConflictDoNothing().execute();
            return dsl.insertInto(GRANT_SOURCE_RULE)
                    .set(GRANT_SOURCE_RULE.SOURCE_ID, "mail:inventory-api")
                    .set(GRANT_SOURCE_RULE.SUBJECT, "item:*")
                    .onConflictDoNothing().execute();
        });
    }

    @Test
    void listsOwnedItems() throws Exception {
        catalog();
        HttpResponse<String> created = HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/accounts"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"provider": "dev", "credential": "inventory-%d", "region": "europe"}
                        """.formatted(System.nanoTime())))
                .build(), HttpResponse.BodyHandlers.ofString());
        JsonNode account = JSON.readTree(created.body());
        String token = account.get("token").asString();
        PlayerId player = new PlayerId(Long.parseLong(account.get("account").get("player_id").asString()));

        transactions.inPlayerTransaction(player, tx -> grants.grant(tx,
                GrantRequest.of("mail:inventory-api", "welcome", new Actor("test"), GrantLine.item("api_hero", 2))));

        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/me/inventory"))
                .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode item = JSON.readTree(response.body()).get("items").get(0);
        assertThat(item.get("item").asString()).isEqualTo("api_hero");
        assertThat(item.get("category").asString()).isEqualTo("api_character");
        assertThat(item.get("rarity").asInt()).isEqualTo(4);
        assertThat(item.get("copies").asInt()).isEqualTo(2);
        assertThat(item.has("first_acquired_at")).isTrue();
    }
}
