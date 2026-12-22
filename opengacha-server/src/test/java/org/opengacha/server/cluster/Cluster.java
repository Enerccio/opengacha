package org.opengacha.server.cluster;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Servers as they run in production: processes of their own with the packaged classes and settings,
 * sharing one Postgres and one Valkey. The game in them has one banner, one shop and some mail.
 */
final class Cluster implements AutoCloseable {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String ALICE = "alice-admin-test-token";
    static final String BOB = "bob-admin-test-token";
    static final int CAMPAIGNS = 40;

    private static final String SETTINGS = """
            opengacha:
              regions: [{ id: 1, code: europe, timezone: Europe/Berlin }]
              auth: { dev-identities: true }
              wallet: { expiry-interval: 1s }
              payments: { fake-stores: true, process-interval: 1s }
              rewards: { job-interval: 1s }
              monitoring: { interval: 1s, rate-interval: 5s, reconciliation-interval: 5s }
              events:
                interval: 200ms
                webhooks:
                  test: { url: "%s", secret: "a-webhook-secret-for-tests-only-32", timeout: 2s }
              admin:
                users:
                  alice: { token-sha256: [12c3937b720c6a6b0fb9a83f92397a15739120b20a26b7548b4fa68e32f9f1d3], roles: [ADMIN] }
                  bob: { token-sha256: [d49d73a505c99eb727394a7e3d956bb85fdfca98f7c702a5ea0936a6217cb7d0], roles: [ADMIN] }
              limits: { player-requests-per-minute: %d }
            """;

    private static final String GAME = """
            currencies: { gem: { kind: premium }, coin: { kind: standard }, ticket: { kind: token } }
            grant_sources: { admin_grant: { allowed: [gem, coin] }, mail: { allowed: [coin] } }
            categories: { unit: { acquisition: { ref: acq } } }
            items: { rare: { category: unit, rarity: 5 }, common: { category: unit, rarity: 3 } }
            pools: { p5: { items: [rare] }, p3: { items: [common] } }
            pity_pools: { pity: { counters: [since_5] } }
            acquisition_rules: { acq: { version: 1, by_rarity: { 5: {}, 3: {} } } }
            banner_types: { kind: { pity_pool: pity, cost: [{ currency: gem, amount: 1 }] } }
            ---
            rate_table:
              id: table
              version: 1
              pity_pool: pity
              weight_scale: 1_000_000
              tiers:
                - { rarity: 5, base: 6_000, pity: { counter: since_5, hard: 90 }, resets: [since_5] }
                - { rarity: 3, base: remainder }
              distribution:
                5: { strategy: uniform, pool: { ref: p5 } }
                3: { strategy: uniform, pool: { ref: p3 } }
            ---
            banner:
              id: fest
              base:
                banner_type: kind
                rate_table: { id: table, version: 1 }
                schedule: { start: "2026-01-01T00:00:00Z", end: "2099-01-01T00:00:00Z" }
            ---
            shop: { id: store, version: 1, offers: [{ id: tickets, grant: { currency: ticket, amount: 1 }, price: { currency: coin, amount: 1 } }] }
            """;

    private final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"));
    private final GenericContainer<?> valkey = new GenericContainer<>(DockerImageName.parse("valkey/valkey:9")).withExposedPorts(6379);
    private final HttpServer webhook;
    private final Path settings;
    private final List<Server> servers = new ArrayList<>();
    /** Every event the webhook got, in the order it got them, repeats included. */
    final List<JsonNode> events = new CopyOnWriteArrayList<>();

    record Response(int status, String raw) {
        JsonNode body() {
            return JSON.readTree(raw);
        }
    }

    /** One server process. */
    static final class Server {
        final Process process;
        final Path log;
        private final String url;
        private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();

        private Server(Process process, Path log, int port) {
            this.process = process;
            this.log = log;
            this.url = "http://127.0.0.1:" + port;
        }

        Response send(String method, String path, @Nullable String token, @Nullable String json) throws IOException, InterruptedException {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url + path)).timeout(Duration.ofSeconds(30))
                    .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json))
                    .header("Content-Type", "application/json");
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body());
        }

        JsonNode ok(String method, String path, @Nullable String token, @Nullable String json) throws IOException, InterruptedException {
            Response response = send(method, path, token, json);
            if (response.status() / 100 != 2) {
                throw new IllegalStateException(method + " " + path + ": " + response.status() + " " + response.raw());
            }
            return response.raw().isEmpty() ? JSON.nullNode() : response.body();
        }
    }

    record Player(String id, String token) {}

    Cluster(int size, int requestsPerMinute) throws Exception {
        postgres.withCommand("postgres", "-c", "max_connections=200", "-c", "shared_preload_libraries=pg_stat_statements");
        org.testcontainers.lifecycle.Startables.deepStart(postgres, valkey).join();
        try (var connection = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                var statement = connection.createStatement()) {
            statement.execute("create role opengacha_app login password 'app'"); // as in production: it cannot rewrite history
        }
        webhook = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        webhook.createContext("/", exchange -> {
            JSON.readTree(exchange.getRequestBody().readAllBytes()).get("events").forEach(events::add);
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        webhook.start();
        settings = Files.createTempFile("opengacha-cluster", ".yml");
        Files.writeString(settings, SETTINGS.formatted("http://127.0.0.1:" + webhook.getAddress().getPort() + "/", requestsPerMinute));
        try {
            for (int i = 0; i < size; i++) { // at once, as after a deployment: only one of them can migrate
                servers.add(launch(i));
            }
            for (Server server : servers) {
                await(server);
            }
            publish();
        } catch (Throwable e) {
            close();
            throw e;
        }
    }

    Server server(int index) {
        return servers.get(index);
    }

    String jdbcUrl() {
        return postgres.getJdbcUrl();
    }

    PostgreSQLContainer postgres() {
        return postgres;
    }

    private Server launch(int index) throws IOException {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        String classpath = Arrays.stream(System.getProperty("java.class.path").split(java.io.File.pathSeparator))
                .filter(entry -> !entry.contains("test-classes")).collect(Collectors.joining(java.io.File.pathSeparator));
        Path log = Files.createTempFile("opengacha-server-" + index + "-", ".log");
        ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx768m", "-cp", classpath,
                "org.opengacha.server.OpenGachaApplication", "--spring.config.additional-location=file:" + settings)
                .redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().putAll(Map.of("OPENGACHA_PORT", String.valueOf(port), "OPENGACHA_DB_HOST", postgres.getHost(),
                "OPENGACHA_DB_PORT", String.valueOf(postgres.getMappedPort(5432)), "OPENGACHA_DB_NAME", postgres.getDatabaseName(),
                "OPENGACHA_DB_USER", "opengacha_app", "OPENGACHA_DB_PASSWORD", "app",
                "OPENGACHA_DB_MIGRATION_USER", postgres.getUsername(), "OPENGACHA_DB_MIGRATION_PASSWORD", postgres.getPassword(),
                "OPENGACHA_VALKEY_HOST", valkey.getHost()));
        builder.environment().put("OPENGACHA_VALKEY_PORT", String.valueOf(valkey.getMappedPort(6379)));
        return new Server(builder.start(), log, port);
    }

    private static void await(Server server) throws Exception {
        long until = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            try {
                if (server.send("GET", "/actuator/health/readiness", null, null).status() == 200) {
                    return;
                }
            } catch (IOException e) {
                // not listening yet
            }
            if (!server.process.isAlive() || System.nanoTime() > until) {
                throw new IllegalStateException("The server did not start:\n" + Files.readString(server.log));
            }
            Thread.sleep(200);
        }
    }

    private void publish() throws Exception {
        StringBuilder game = new StringBuilder(GAME);
        for (int i = 0; i < CAMPAIGNS; i++) {
            game.append("---\nmail_campaign: { id: mail-").append(i)
                    .append(", title: Hello, attachments: [{ currency: coin, amount: 1 }], claim_window: { until: \"2099-01-01T00:00:00Z\" } }\n");
        }
        Server s = server(0);
        s.ok("POST", "/admin/catalog/import", ALICE,
                JSON.writeValueAsString(Map.of("files", List.of(Map.of("name", "game.yaml", "content", game.toString())))));
        for (String action : List.of("approve", "publish")) { // a banner needs its rate table published
            s.ok("POST", "/admin/catalog/rate_table/" + action, BOB, "{\"id\": \"table\", \"version\": 1}");
        }
        for (String action : List.of("approve", "publish")) {
            s.ok("POST", "/admin/catalog/banner/" + action, BOB, "{\"id\": \"fest\"}");
            s.ok("POST", "/admin/catalog/shop/" + action, BOB, "{\"id\": \"store\", \"version\": 1}");
            for (int i = 0; i < CAMPAIGNS; i++) {
                s.ok("POST", "/admin/campaigns/mail/mail-" + i + "/" + action, BOB, null);
            }
        }
    }

    /** A new player with this much of gem and coin. */
    Player player(String name, long funds) throws Exception {
        JsonNode created = server(0).ok("POST", "/accounts", null, "{\"provider\": \"dev\", \"credential\": \"" + name + "\", \"region\": \"europe\"}");
        Player player = new Player(created.get("account").get("player_id").asString(), created.get("token").asString());
        server(0).ok("POST", "/admin/players/" + player.id() + "/grants", ALICE, "{\"source_ref\": \"start-" + name + "\", \"items\": [{\"currency\": \"gem\", \"amount\": "
                + funds + "}, {\"currency\": \"coin\", \"amount\": " + funds + "}]}");
        return player;
    }

    static String pull(int count, String key) {
        return "{\"banner_id\": \"fest\", \"count\": " + count + ", \"idempotency_key\": \"" + key + "\"}";
    }

    static String buy(String key) {
        return "{\"offer_id\": \"tickets\", \"idempotency_key\": \"" + key + "\"}";
    }

    @Override
    public void close() throws IOException {
        for (Server server : servers) {
            server.process.destroyForcibly().onExit().join();
            Files.deleteIfExists(server.log);
        }
        webhook.stop(0);
        Files.deleteIfExists(settings);
        valkey.stop();
        postgres.stop();
    }
}
