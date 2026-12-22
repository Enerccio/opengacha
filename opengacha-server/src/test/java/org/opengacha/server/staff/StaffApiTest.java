package org.opengacha.server.staff;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.opengacha.server.TestcontainersConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Signing in to the admin API: database users from proposal to lockout, and another service's tokens. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {"opengacha.staff.database.enabled=true",
        "opengacha.staff.token-service.enabled=true"})
@Import(TestcontainersConfiguration.class)
class StaffApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String ALICE = "alice-admin-test-token";
    private static final String BOB = "bob-admin-test-token";
    private static final String SAM = "sam-support-test-token";
    private static HttpServer service;

    @Value("${local.server.port}")
    int port;

    @DynamicPropertySource
    static void tokenService(DynamicPropertyRegistry registry) throws Exception {
        service = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        service.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] answer = "{\"name\": \"tina\", \"roles\": [\"VIEWER\"]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(body.contains("tinas-token") ? 200 : body.contains("trouble") ? 500 : 401, body.contains("tinas-token") ? answer.length : -1);
            if (body.contains("tinas-token")) {
                exchange.getResponseBody().write(answer);
            }
            exchange.close();
        });
        service.start();
        registry.add("opengacha.staff.token-service.url", () -> "http://127.0.0.1:" + service.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        service.stop(0);
    }

    private HttpResponse<String> send(String method, String path, @Nullable String token, @Nullable String json) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json))
                .header("Content-Type", "application/json");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode ok(String method, String path, @Nullable String token, @Nullable String json) throws Exception {
        HttpResponse<String> response = send(method, path, token, json);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return response.body().isEmpty() ? JSON.nullNode() : JSON.readTree(response.body());
    }

    private int status(String method, String path, @Nullable String token, @Nullable String json) throws Exception {
        return send(method, path, token, json).statusCode();
    }

    private String change(String json) throws Exception {
        return ok("POST", "/admin/staff-changes", ALICE, json).get("change_id").asString();
    }

    @Test
    void aDatabaseUser() throws Exception {
        String create = "{\"action\": \"create\", \"name\": \"carol\", \"roles\": [\"catalog\"], \"reason\": \"new\"}";
        assertThat(status("POST", "/admin/staff-changes", SAM, create)).isEqualTo(403);
        assertThat(status("GET", "/admin/staff", SAM, null)).isEqualTo(403);
        String id = change(create);
        assertThat(status("POST", "/admin/staff-changes/" + id + "/approve", ALICE, null)).isEqualTo(403);
        String code = ok("POST", "/admin/staff-changes/" + id + "/approve", BOB, null).get("setup_code").asString();
        assertThat(ok("GET", "/admin/staff-changes?all=true", BOB, null).toString()).contains("carol").doesNotContain(code).doesNotContain("setup_code");

        assertThat(status("POST", "/admin/sessions", null, "{\"name\": \"carol\", \"password\": \"" + code + "\"}")).isEqualTo(401);
        ok("POST", "/admin/password", null, "{\"name\": \"carol\", \"password\": \"" + code + "\", \"new_password\": \"a long password\"}");
        String login = "{\"name\": \"carol\", \"password\": \"a long password\"}";
        JsonNode session = ok("POST", "/admin/sessions", null, login);
        String token = session.get("token").asString();
        JsonNode me = ok("GET", "/admin/me", token, null);
        assertThat(me.get("name").asString()).isEqualTo("carol");
        assertThat(me.get("roles").toString()).isEqualTo("[\"catalog\"]");
        assertThat(status("POST", "/admin/staff-changes", token, create)).as("not an admin").isEqualTo(403);

        String other = ok("POST", "/admin/sessions", null, login).get("token").asString();
        ok("POST", "/admin/sessions/end", other, null);
        assertThat(status("GET", "/admin/me", other, null)).as("signed out").isEqualTo(401);
        assertThat(status("GET", "/admin/me", token, null)).as("the other session").isEqualTo(200);

        ok("POST", "/admin/staff-changes/" + change("{\"action\": \"roles\", \"name\": \"carol\", \"roles\": [\"viewer\"], \"reason\": \"less\"}") + "/approve", BOB, null);
        assertThat(status("GET", "/admin/me", token, null)).as("new roles need a new session").isEqualTo(401);
        String again = ok("POST", "/admin/sessions", null, login).get("token").asString();
        ok("POST", "/admin/staff/carol/disable", ALICE, "{\"reason\": \"left\"}");
        assertThat(status("GET", "/admin/me", again, null)).as("disabled").isEqualTo(401);
        assertThat(status("POST", "/admin/sessions", null, login)).isEqualTo(401);
    }

    @Test
    void guessingEnds() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertThat(status("POST", "/admin/sessions", null, "{\"name\": \"Mallory\", \"password\": \"guess " + i + "\"}")).isEqualTo(401);
        }
        HttpResponse<String> refused = send("POST", "/admin/sessions", null, "{\"name\": \"mallory\", \"password\": \"guess\"}");
        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(status("POST", "/admin/sessions", null, "{\"name\": \"somebody\", \"password\": \"x\"}")).as("others can still try").isEqualTo(401);
    }

    @Test
    void anotherServicesToken() throws Exception {
        assertThat(ok("GET", "/admin/me", "tinas-token", null).get("name").asString()).isEqualTo("tina");
        assertThat(status("POST", "/admin/catalog/import", "tinas-token", "{\"files\": []}")).isEqualTo(403);
        assertThat(status("GET", "/admin/me", "unknown-token", null)).isEqualTo(401);
        assertThat(status("GET", "/admin/me", "trouble", null)).isEqualTo(503);
        assertThat(status("GET", "/admin/me", ALICE, null)).as("the configuration comes first").isEqualTo(200);
    }
}
