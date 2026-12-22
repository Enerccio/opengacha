package org.opengacha.server.staff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSimpleBindRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryOperationInterceptor;
import com.unboundid.ldap.sdk.SimpleBindRequest;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.server.admin.AdminRole;
import org.opengacha.testing.MutableClock;

/** Each login against a stand-in for the service behind it. */
class StaffLoginModulesTest {

    private static final String TENANT = "11111111-2222-3333-4444-555555555555";
    private static final StaffLogin.Attempt ATTEMPT = new StaffLogin.Attempt(URI.create("https://admin.test/console/login/callback/x"), "the-state", "the-secret");

    private record Request(String path, Map<String, String> query, String body, Map<String, String> form, String authorization) {}

    private record Answer(int status, String body) {}

    private HttpServer server;
    private String url;
    private int calls;
    private volatile Function<Request, Answer> answer = request -> new Answer(500, "");

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls++;
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Answer found = answer.apply(new Request(exchange.getRequestURI().getPath(), parameters(exchange.getRequestURI().getRawQuery()), body,
                    parameters(body), exchange.getRequestHeaders().getFirst("Authorization")));
            byte[] bytes = found.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(found.status(), bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static Map<String, String> parameters(String text) {
        Map<String, String> found = new HashMap<>();
        for (String pair : text == null ? new String[0] : text.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2) {
                found.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8), URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
        }
        return found;
    }

    // ---------------------------------------------------------------- your own token service

    @Test
    void tokenService() {
        MutableClock clock = MutableClock.at(Instant.parse("2027-01-15T00:00:00Z"));
        answer = request -> !"Bearer service-secret".equals(request.authorization()) ? new Answer(500, "")
                : request.body().equals("{\"token\":\"good\"}") ? new Answer(200, "{\"name\": \"Alice@corp.test\", \"roles\": [\"admin\", \"other\"]}")
                : request.body().equals("{\"token\":\"roleless\"}") ? new Answer(200, "{\"name\": \"rob\", \"roles\": []}")
                : request.body().equals("{\"token\":\"nameless\"}") ? new Answer(200, "{\"roles\": [\"ADMIN\"]}")
                : request.body().equals("{\"token\":\"broken\"}") ? new Answer(200, "<html>") : new Answer(401, "");
        TokenServiceLogin login = new TokenServiceLogin(
                new StaffProperties.TokenService(true, URI.create(url + "/check"), "service-secret", null, null, "corp.test", null), clock);
        assertThat(login.token("good")).contains(new StaffMember("alice", Set.of(AdminRole.ADMIN), "token-service", 0));
        assertThat(login.token("good")).isPresent();
        assertThat(calls).as("believed for a minute").isEqualTo(1);
        clock.advance(Duration.ofMinutes(1));
        answer = request -> new Answer(401, "");
        assertThat(login.token("good")).as("revoked").isEmpty();
        assertThat(login.token("bad")).isEmpty();
    }

    @Test
    void tokenServiceWithUselessAnswers() {
        TokenServiceLogin login = new TokenServiceLogin(new StaffProperties.TokenService(true, URI.create(url), null, null, null, null, null),
                MutableClock.at(Instant.EPOCH));
        answer = request -> new Answer(200, "{\"name\": \"rob\", \"roles\": []}");
        assertThat(login.token("no role")).isEmpty();
        answer = request -> new Answer(200, "{\"roles\": [\"ADMIN\"]}");
        assertThat(login.token("no name")).isEmpty();
        answer = request -> new Answer(200, "<html>");
        assertThatExceptionOfType(StaffLogin.Unavailable.class).isThrownBy(() -> login.token("no json"));
        answer = request -> new Answer(302, "");
        assertThatExceptionOfType(StaffLogin.Unavailable.class).isThrownBy(() -> login.token("a redirect"));
        server.stop(0);
        assertThatExceptionOfType(StaffLogin.Unavailable.class).isThrownBy(() -> login.token("no server"));
        assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> new TokenServiceLogin(
                new StaffProperties.TokenService(true, URI.create("http://auth.example.com"), null, null, null, null, null), MutableClock.at(Instant.EPOCH)))
                .withMessageContaining("https://");
    }

    // ---------------------------------------------------------------- Entra

    private EntraLogin entra() {
        return new EntraLogin(new StaffProperties.Entra(true, TENANT, "our-app", "app-secret", URI.create(url), "corp.test",
                Map.of(AdminRole.ADMIN, List.of("OpenGacha.Admin"), AdminRole.VIEWER, List.of("group-id"))));
    }

    private JWTClaimsSet.Builder claims() {
        return new JWTClaimsSet.Builder().issuer(url + "/" + TENANT + "/v2.0").audience("our-app").subject("sub").issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plusSeconds(600))).claim("preferred_username", "Alice@corp.test")
                .claim("roles", List.of("OpenGacha.Admin"));
    }

    private static String sign(RSAKey key, JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    @Test
    void entraInTheBrowser() throws Exception {
        RSAKey key = new RSAKeyGenerator(2048).keyID("k").generate();
        EntraLogin login = entra();
        Map<String, String> sent = parameters(login.start(ATTEMPT).getRawQuery());
        assertThat(login.start(ATTEMPT).toString()).startsWith(url + "/" + TENANT + "/oauth2/v2.0/authorize?").doesNotContain("the-secret");
        assertThat(sent).containsEntry("state", "the-state").containsEntry("client_id", "our-app").containsEntry("code_challenge_method", "S256")
                .containsEntry("redirect_uri", ATTEMPT.callback().toString());

        String[] nonce = {sent.get("nonce")};
        answer = request -> {
            if (request.path().endsWith("/keys")) {
                return new Answer(200, new JWKSet(key.toPublicJWK()).toString());
            }
            boolean right = "the-code".equals(request.form().get("code")) && "the-secret".equals(request.form().get("code_verifier"))
                    && "app-secret".equals(request.form().get("client_secret"));
            try {
                return right ? new Answer(200, "{\"id_token\": \"" + sign(key, claims().claim("nonce", nonce[0]).build()) + "\"}")
                        : new Answer(400, "{\"error\": \"invalid_grant\"}");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        assertThat(login.finish(ATTEMPT, Map.of("code", "the-code"))).contains(new StaffMember("alice", Set.of(AdminRole.ADMIN), "entra", 0));
        assertThat(login.finish(ATTEMPT, Map.of("code", "another"))).isEmpty();
        assertThat(login.finish(ATTEMPT, Map.of("error", "access_denied"))).isEmpty();
        nonce[0] = "of another sign-in";
        assertThat(login.finish(ATTEMPT, Map.of("code", "the-code"))).as("a replayed answer").isEmpty();
    }

    @Test
    void entraTokensForTheApi() throws Exception {
        RSAKey key = new RSAKeyGenerator(2048).keyID("k").generate();
        RSAKey foreign = new RSAKeyGenerator(2048).keyID("k").generate();
        answer = request -> new Answer(200, new JWKSet(key.toPublicJWK()).toString());
        EntraLogin login = entra();
        assertThat(login.token(sign(key, claims().claim("scp", "access").build()))).isPresent();
        assertThat(login.token(sign(key, claims().claim("scp", "access").claim("roles", null).claim("groups", List.of("group-id")).build())).orElseThrow().roles())
                .containsExactly(AdminRole.VIEWER);
        assertThat(login.token(sign(key, claims().build()))).as("an ID token").isEmpty();
        assertThat(login.token(sign(foreign, claims().claim("scp", "access").build()))).as("signed by somebody else").isEmpty();
        assertThat(login.token(sign(key, claims().claim("scp", "access").audience("another-app").build()))).isEmpty();
        assertThat(login.token(sign(key, claims().claim("scp", "access").issuer("https://evil.test").build()))).isEmpty();
        assertThat(login.token(sign(key, claims().claim("scp", "access").expirationTime(Date.from(Instant.now().minusSeconds(600))).build()))).isEmpty();
        assertThat(login.token(sign(key, claims().claim("scp", "access").claim("roles", List.of("Else")).build()))).as("no role here").isEmpty();
        assertThat(login.token("not-a-jwt")).isEmpty();
        assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> new EntraLogin(
                new StaffProperties.Entra(true, "common", "a", "b", null, null, Map.of(AdminRole.ADMIN, List.of("x"))))).withMessageContaining("GUID");
    }

    // ---------------------------------------------------------------- CAS

    @Test
    void cas() {
        CasLogin login = new CasLogin(new StaffProperties.Cas(true, URI.create(url + "/cas/"), null, null, "corp.test", Map.of(AdminRole.CATALOG, List.of("designers"))));
        String service = ATTEMPT.callback() + "?state=the-state";
        assertThat(login.start(ATTEMPT).toString()).startsWith(url + "/cas/login?service=");
        assertThat(parameters(login.start(ATTEMPT).getRawQuery())).containsEntry("service", service);

        String success = """
                <cas:serviceResponse xmlns:cas="http://www.yale.edu/tp/cas"><cas:authenticationSuccess>
                  <cas:user>Carol</cas:user>
                  <cas:attributes><cas:memberOf>players</cas:memberOf><cas:memberOf>Designers</cas:memberOf></cas:attributes>
                </cas:authenticationSuccess></cas:serviceResponse>""";
        answer = request -> new Answer(200, request.path().equals("/cas/p3/serviceValidate") && service.equals(request.query().get("service"))
                && "ST-1".equals(request.query().get("ticket")) ? success
                : "<cas:serviceResponse xmlns:cas=\"http://www.yale.edu/tp/cas\"><cas:authenticationFailure code=\"INVALID_TICKET\">no</cas:authenticationFailure></cas:serviceResponse>");
        assertThat(login.finish(ATTEMPT, Map.of("ticket", "ST-1"))).contains(new StaffMember("carol", Set.of(AdminRole.CATALOG), "cas", 0));
        assertThat(login.finish(ATTEMPT, Map.of("ticket", "ST-2"))).isEmpty();
        assertThat(login.finish(ATTEMPT, Map.of())).isEmpty();
        answer = request -> new Answer(200, success.replace("Designers", "janitors"));
        assertThat(login.finish(ATTEMPT, Map.of("ticket", "ST-1"))).isEmpty();
        answer = request -> new Answer(200, "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>" + success.replace("Carol", "&e;"));
        assertThatExceptionOfType(StaffLogin.Unavailable.class).isThrownBy(() -> login.finish(ATTEMPT, Map.of("ticket", "ST-1")));
    }

    // ---------------------------------------------------------------- Active Directory

    @Test
    void activeDirectory() throws Exception {
        InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig("dc=corp,dc=test");
        config.setSchema(null);
        config.setListenerConfigs(com.unboundid.ldap.listener.InMemoryListenerConfig.createLDAPConfig("ldap", InetAddress.getByName("127.0.0.1"), 0, null));
        config.addInMemoryOperationInterceptor(new InMemoryOperationInterceptor() {
            @Override
            public void processSimpleBindRequest(InMemoryInterceptedSimpleBindRequest request) { // Active Directory takes alice@corp.test for a DN
                SimpleBindRequest bind = request.getRequest();
                if (bind.getBindDN().endsWith("@corp.test")) {
                    request.setRequest(new SimpleBindRequest("cn=" + bind.getBindDN().replace("@corp.test", "") + ",dc=corp,dc=test", bind.getPassword().getValue()));
                }
            }
        });
        InMemoryDirectoryServer directory = new InMemoryDirectoryServer(config);
        directory.add("dn: dc=corp,dc=test", "objectClass: domain", "dc: corp");
        directory.add("dn: cn=alice,dc=corp,dc=test", "objectClass: user", "cn: alice", "userPrincipalName: alice@corp.test", "userPassword: right",
                "memberOf: CN=Game Admins,OU=Groups,DC=corp,DC=test", "memberOf: CN=Everyone,DC=corp,DC=test");
        directory.add("dn: cn=rob,dc=corp,dc=test", "objectClass: user", "cn: rob", "userPrincipalName: rob@corp.test", "userPassword: right",
                "memberOf: CN=Everyone,DC=corp,DC=test");
        directory.startListening();
        URI ldap = URI.create("ldap://127.0.0.1:" + directory.getListenPort());
        Map<AdminRole, List<String>> roles = Map.of(AdminRole.ADMIN, List.of("game admins"));
        try {
            ActiveDirectoryLogin login = new ActiveDirectoryLogin(new StaffProperties.ActiveDirectory(true, "corp.test", ldap, null, true, roles));
            StaffMember alice = new StaffMember("alice", Set.of(AdminRole.ADMIN), "active-directory", 0);
            assertThat(login.password("alice", "right")).contains(alice);
            assertThat(login.password("ALICE@corp.test", "right")).as("the same person").contains(alice);
            assertThat(login.password("alice", "wrong")).isEmpty();
            assertThat(login.password("alice", "")).as("an anonymous bind").isEmpty();
            assertThat(login.password("*", "right")).isEmpty();
            assertThat(login.password("nobody", "right")).isEmpty();
            assertThat(login.password("rob", "right")).as("in no group that counts").isEmpty();
            directory.shutDown(true);
            assertThatExceptionOfType(StaffLogin.Unavailable.class).isThrownBy(() -> login.password("alice", "right"));
        } finally {
            directory.shutDown(true);
        }
        assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> new ActiveDirectoryLogin(
                new StaffProperties.ActiveDirectory(true, "corp.test", ldap, null, false, roles))).withMessageContaining("ldaps://");
    }
}
