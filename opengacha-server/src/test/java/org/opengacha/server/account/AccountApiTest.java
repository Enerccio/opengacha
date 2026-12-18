package org.opengacha.server.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.PlayerId;
import org.opengacha.server.TestcontainersConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The account API end to end: real Postgres, real Valkey, the dev identity provider. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class AccountApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    int port;

    private record Response(int status, JsonNode body) {}

    private Response send(String method, String path, @Nullable String token, @Nullable String json) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json))
                .header("Content-Type", "application/json");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        JsonNode body = response.body().isEmpty() ? JSON.nullNode() : JSON.readTree(response.body());
        return new Response(response.statusCode(), body);
    }

    private static String unique(String name) {
        return name + "-" + System.nanoTime();
    }

    @Test
    void createLogInAndLogOut() throws Exception {
        String subject = unique("alice");
        Response created = send("POST", "/accounts", null, """
                {"provider": "dev", "credential": "%s", "region": "europe", "display_name": "Alice", "jurisdiction": "de"}
                """.formatted(subject));

        assertThat(created.status()).isEqualTo(201);
        String token = created.body().get("token").asString();
        JsonNode account = created.body().get("account");
        assertThat(account.get("region").asString()).isEqualTo("europe");
        assertThat(account.get("display_name").asString()).isEqualTo("Alice");
        assertThat(account.get("jurisdiction").asString()).isEqualTo("DE");
        assertThat(account.get("age_status").asString()).isEqualTo("UNKNOWN");
        assertThat(account.has("account_class")).as("never shown to players").isFalse();
        PlayerId id = new PlayerId(Long.parseLong(account.get("player_id").asString()));
        assertThat(id.region().value()).isEqualTo(1);

        Response me = send("GET", "/me", token, null);
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.body().get("player_id").asString()).isEqualTo(id.toString());

        Response login = send("POST", "/sessions", null, """
                {"provider": "dev", "credential": "%s", "region": "europe"}
                """.formatted(subject));
        assertThat(login.status()).isEqualTo(200);
        String second = login.body().get("token").asString();
        assertThat(second).isNotEqualTo(token);

        assertThat(send("DELETE", "/sessions/current", token, null).status()).isEqualTo(204);
        assertThat(send("GET", "/me", token, null).status()).isEqualTo(401);
        assertThat(send("GET", "/me", second, null).status()).isEqualTo(200);

        assertThat(send("DELETE", "/sessions", second, null).status()).isEqualTo(204);
        assertThat(send("GET", "/me", second, null).status()).isEqualTo(401);
    }

    @Test
    void oneAccountPerRegionAndTheDirectory() throws Exception {
        String subject = unique("bob");
        String body = """
                {"provider": "dev", "credential": "%s", "region": "%s"}
                """;
        assertThat(send("POST", "/accounts", null, body.formatted(subject, "europe")).status()).isEqualTo(201);
        Response again = send("POST", "/accounts", null, body.formatted(subject, "europe"));
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.body().get("code").asString()).isEqualTo("conflict");
        assertThat(send("POST", "/sessions", null, body.formatted(subject, "asia")).status()).isEqualTo(404);
        assertThat(send("POST", "/accounts", null, body.formatted(subject, "asia")).status()).isEqualTo(201);

        Response directory = send("POST", "/accounts/directory", null, """
                {"provider": "dev", "credential": "%s"}
                """.formatted(subject));

        assertThat(directory.body().get("accounts").valueStream().map(entry -> entry.get("region").asString()).toList())
                .containsExactly("europe", "asia");
    }

    @Test
    void updatingTheAccount() throws Exception {
        String token = send("POST", "/accounts", null, """
                {"provider": "dev", "credential": "%s", "region": "asia"}
                """.formatted(unique("carol"))).body().get("token").asString();

        Response updated = send("PATCH", "/me", token, """
                {"display_name": "Carol", "age_status": "adult"}
                """);
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.body().get("display_name").asString()).isEqualTo("Carol");
        assertThat(updated.body().get("age_status").asString()).isEqualTo("ADULT");

        Response again = send("PATCH", "/me", token, """
                {"age_status": "minor"}
                """);
        assertThat(again.status()).isEqualTo(409);

        Response bad = send("PATCH", "/me", token, """
                {"display_name": ""}
                """);
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.body().get("field").asString()).isEqualTo("display_name");
    }

    @Test
    void unauthenticatedAndBadRequests() throws Exception {
        Response noToken = send("GET", "/me", null, null);
        assertThat(noToken.status()).isEqualTo(401);
        assertThat(noToken.body().get("code").asString()).isEqualTo("unauthenticated");

        assertThat(send("GET", "/me", "ogs_forged", null).status()).isEqualTo(401);

        Response provider = send("POST", "/sessions", null, """
                {"provider": "nope", "credential": "x", "region": "europe"}
                """);
        assertThat(provider.status()).isEqualTo(400);
        assertThat(provider.body().get("field").asString()).isEqualTo("provider");

        Response region = send("POST", "/accounts", null, """
                {"provider": "dev", "credential": "x", "region": "mars"}
                """);
        assertThat(region.status()).isEqualTo(404);
        assertThat(region.body().get("entity").asString()).isEqualTo("Region");
    }
}
