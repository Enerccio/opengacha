package org.opengacha.server.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.opengacha.server.TestcontainersConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

/** What holds for every endpoint: who gets in, how much they may send, and what a busy database looks like. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {"opengacha.limits.body-size=2KB", "opengacha.limits.import-size=4KB",
        "opengacha.limits.address-requests-per-minute=8", "server.forward-headers-strategy=native", "spring.datasource.hikari.maximum-pool-size=1",
        "spring.datasource.hikari.connection-timeout=400"})
@Import(TestcontainersConfiguration.class)
class RequestSecurityTest {

    /** The only endpoints that work without a token. Think twice before adding one. */
    private static final Set<String> OPEN = Set.of("POST /accounts", "POST /accounts/directory", "POST /sessions", "POST /payments/{platform}/notifications",
            "POST /admin/sessions", "POST /admin/password"); // these two check a name and a password

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    int port;

    @Autowired
    RequestMappingHandlerMapping requestMappingHandlerMapping;

    @Autowired
    DataSource database;

    @Autowired
    StringRedisTemplate redis;

    private HttpResponse<String> send(String method, String path, @Nullable String token, HttpRequest.BodyPublisher body, String address)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).method(method, body)
                .header("Content-Type", "application/json").header("X-Forwarded-For", address);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> login(String address) throws Exception {
        return send("POST", "/sessions", null, HttpRequest.BodyPublishers.ofString("{\"provider\": \"dev\", \"credential\": \"nobody\", \"region\": \"europe\"}"),
                address);
    }

    private String player(String name, String address) throws Exception {
        HttpResponse<String> created = send("POST", "/accounts", null, HttpRequest.BodyPublishers.ofString(
                "{\"provider\": \"dev\", \"credential\": \"" + name + "\", \"region\": \"europe\"}"), address);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return JSON.readTree(created.body()).get("token").asString();
    }

    @Test
    void everyEndpointNeedsTheRightToken() throws Exception {
        String player = player("everywhere", "198.51.100.1");
        Set<String> open = new TreeSet<>();
        int checked = 0;
        for (Map.Entry<RequestMappingInfo, HandlerMethod> mapping : requestMappingHandlerMapping.getHandlerMethods().entrySet()) {
            if (!mapping.getValue().getBeanType().getPackageName().startsWith("org.opengacha")) {
                continue; // Spring's error page
            }
            for (String pattern : mapping.getKey().getPatternValues()) {
                Set<RequestMethod> methods = mapping.getKey().getMethodsCondition().getMethods();
                assertThat(methods).as(pattern).isNotEmpty();
                for (RequestMethod method : methods) {
                    String endpoint = method + " " + pattern;
                    String path = pattern.replaceAll("\\{[^}]+}", "1");
                    if (send(method.name(), path, null, HttpRequest.BodyPublishers.ofString("{}"), "198.51.100.2").statusCode() != 401) {
                        open.add(endpoint);
                    }
                    if (pattern.startsWith("/admin") && !OPEN.contains(endpoint) || pattern.startsWith("/internal")) {
                        assertThat(send(method.name(), path, player, HttpRequest.BodyPublishers.ofString("{}"), "198.51.100.2").statusCode())
                                .as("a player: " + endpoint).isEqualTo(401);
                    }
                    checked++;
                }
            }
        }
        assertThat(open).isEqualTo(new TreeSet<>(OPEN));
        assertThat(checked).isGreaterThan(50);
        for (String path : new String[] {"/actuator", "/actuator/metrics", "/actuator/info", "/actuator/env", "/actuator/heapdump", "/nothing/here"}) {
            assertThat(send("GET", path, null, HttpRequest.BodyPublishers.noBody(), "198.51.100.2").statusCode()).as(path).isEqualTo(401);
        }
    }

    @Test
    void largeBodiesAreRefused() throws Exception {
        String large = "{\"provider\": \"" + "x".repeat(3000) + "\"}";
        HttpResponse<String> refused = send("POST", "/sessions", null, HttpRequest.BodyPublishers.ofString(large), "198.51.100.3");
        assertThat(refused.statusCode()).isEqualTo(413);
        assertThat(refused.body()).contains("at most 2048 bytes");
        HttpRequest.BodyPublisher chunked = HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(large.getBytes(StandardCharsets.UTF_8)));
        assertThat(send("POST", "/sessions", null, chunked, "198.51.100.3").statusCode()).as("without a length").isEqualTo(413);
        HttpRequest.BodyPublisher small = HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(
                "{\"provider\": \"dev\", \"credential\": \"nobody\", \"region\": \"europe\"}".getBytes(StandardCharsets.UTF_8)));
        assertThat(send("POST", "/sessions", null, small, "198.51.100.3").statusCode()).as("read as usual").isEqualTo(404);

        String bundle = "{\"files\": [{\"name\": \"a.yaml\", \"content\": \"" + "#".repeat(3000) + "\"}]}";
        assertThat(send("POST", "/admin/catalog/import", "alice-admin-test-token", HttpRequest.BodyPublishers.ofString(bundle), "198.51.100.3").statusCode())
                .as("bundles have a limit of their own").isNotEqualTo(413);
        assertThat(send("POST", "/admin/catalog/import", "alice-admin-test-token", HttpRequest.BodyPublishers.ofString(bundle + " ".repeat(2000)),
                "198.51.100.3").statusCode()).isEqualTo(413);
    }

    @Test
    void anAddressCanOnlyTrySoOften() throws Exception {
        for (int i = 0; i < 8; i++) {
            assertThat(login("198.51.100.4").statusCode()).isEqualTo(404);
        }
        HttpResponse<String> refused = login("198.51.100.4");
        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(Integer.parseInt(refused.headers().firstValue("Retry-After").orElseThrow())).isBetween(1, 60);
        assertThat(login("198.51.100.5").statusCode()).as("somebody else").isEqualTo(404);
        assertThat(redis.getExpire("og:rate:address:198.51.100.4")).isPositive();
    }

    @Test
    void aBusyDatabaseMeansTryAgain() throws Exception {
        try (Connection onlyOne = database.getConnection()) {
            HttpResponse<String> response = login("198.51.100.6");
            assertThat(response.statusCode()).as(response.body()).isEqualTo(503);
            assertThat(response.body()).contains("\"code\":\"unavailable\"").doesNotContain("Hikari").doesNotContain("SQL");
            assertThat(onlyOne.isClosed()).isFalse();
        }
        assertThat(login("198.51.100.6").statusCode()).isEqualTo(404);
    }
}
