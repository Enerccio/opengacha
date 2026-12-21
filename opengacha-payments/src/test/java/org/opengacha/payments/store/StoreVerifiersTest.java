package org.opengacha.payments.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.value.Money;

/** The real verifiers, against keys and a stand-in for Google made here. */
class StoreVerifiersTest {

    private static final PlayerId PLAYER = PlayerId.of(new RegionId(2), 77);

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String jws(Map<String, ?> header, Map<String, ?> payload, PrivateKey key, String algorithm) throws Exception {
        String unsigned = encode(Jws.JSON.writeValueAsBytes(header)) + "." + encode(Jws.JSON.writeValueAsBytes(payload));
        Signature signature = Signature.getInstance(algorithm);
        signature.initSign(key);
        signature.update(unsigned.getBytes(StandardCharsets.US_ASCII));
        return unsigned + "." + encode(signature.sign());
    }

    private static Map<String, Object> with(Map<String, ?> map, String key, Object value) {
        Map<String, Object> copy = new HashMap<>(map);
        copy.put(key, value);
        return copy;
    }

    // ---------------------------------------------------------------- Apple

    /** A certificate chain like Apple's: root, intermediate, and a leaf with App Store marker extensions. */
    private static final class Chain {
        final KeyStore store;

        Chain(Path dir, boolean marked) throws Exception {
            Path file = dir.resolve("keys.p12");
            keytool(file, "-genkeypair", "-alias", "root", "-dname", "CN=Root", "-ext", "bc:c");
            keytool(file, "-genkeypair", "-alias", "mid", "-dname", "CN=Mid", "-signer", "root", "-ext", "bc:c=0",
                    "-ext", "1.2.840.113635.100.6.2.1=05:00");
            List<String> leaf = new ArrayList<>(List.of("-genkeypair", "-alias", "leaf", "-dname", "CN=Leaf", "-signer", "mid"));
            if (marked) {
                leaf.addAll(List.of("-ext", "1.2.840.113635.100.6.11.1=05:00"));
            }
            keytool(file, leaf.toArray(String[]::new));
            store = KeyStore.getInstance(file.toFile(), "secret".toCharArray());
        }

        private static void keytool(Path file, String... arguments) throws Exception {
            List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString()));
            command.addAll(List.of(arguments));
            command.addAll(List.of("-keyalg", "EC", "-groupname", "secp256r1", "-validity", "3650", "-keystore", file.toString(),
                    "-storepass", "secret"));
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.waitFor()).as(output).isZero();
        }

        X509Certificate root() throws Exception {
            return (X509Certificate) store.getCertificate("root");
        }

        String sign(Map<String, ?> payload) throws Exception {
            List<String> x5c = new ArrayList<>();
            for (String alias : List.of("leaf", "mid", "root")) {
                x5c.add(Base64.getEncoder().encodeToString(store.getCertificate(alias).getEncoded()));
            }
            return jws(Map.of("alg", "ES256", "x5c", x5c), payload, (PrivateKey) store.getKey("leaf", "secret".toCharArray()),
                    "SHA256withECDSAinP1363Format");
        }
    }

    @Test
    void apple(@TempDir Path dir, @TempDir Path otherDir, @TempDir Path unmarkedDir) throws Exception {
        Chain chain = new Chain(dir, true);
        long now = System.currentTimeMillis() + 60_000; // after every certificate here was made
        Map<String, Object> transaction = Map.of("transactionId", "2000", "productId", "com.example.gems", "bundleId", "com.example",
                "environment", "Production", "purchaseDate", now, "signedDate", now, "quantity", 2, "price", 1990, "currency", "EUR",
                "appAccountToken", AccountToken.uuid(PLAYER).toString());
        AppleVerifier apple = new AppleVerifier("com.example", chain.root(), false);

        VerifiedPurchase purchase = apple.verifyReceipt(chain.sign(transaction));
        assertThat(purchase).isEqualTo(new VerifiedPurchase("2000", "com.example.gems", 2, Instant.ofEpochMilli(now),
                Money.of(199, "EUR"), PLAYER, false));
        assertThat(apple.verifyReceipt(chain.sign(with(with(transaction, "price", 160_000), "currency", "JPY"))).price())
                .isEqualTo(Money.of(160, "JPY"));

        assertThat(error(() -> apple.verifyReceipt(sign(chain, with(transaction, "bundleId", "com.other")))).message()).contains("another app");
        assertThat(error(() -> apple.verifyReceipt(sign(chain, with(transaction, "environment", "Sandbox")))).message()).contains("sandbox");
        assertThat(error(() -> apple.verifyReceipt(sign(chain, with(transaction, "revocationDate", now)))).message()).contains("refunded");
        assertThat(new AppleVerifier("com.example", chain.root(), true)
                .verifyReceipt(chain.sign(with(transaction, "environment", "Sandbox"))).sandbox()).isTrue();

        // forged: a changed payload, somebody else's chain, a certificate Apple issued for something else, no signature
        String[] parts = chain.sign(transaction).split("\\.");
        String changed = parts[0] + "." + encode(Jws.JSON.writeValueAsBytes(with(transaction, "quantity", 9))) + "." + parts[2];
        assertThat(error(() -> apple.verifyReceipt(changed)).message()).contains("signature");
        Chain stranger = new Chain(otherDir, true);
        assertThat(error(() -> apple.verifyReceipt(sign(stranger, transaction)))).isInstanceOf(DomainError.Validation.class);
        Chain unmarked = new Chain(unmarkedDir, false);
        assertThat(error(() -> new AppleVerifier("com.example", rootOf(unmarked), false).verifyReceipt(sign(unmarked, transaction)))
                .message()).contains("not one for App Store data");
        assertThat(error(() -> apple.verifyReceipt("{}"))).isInstanceOf(DomainError.Validation.class);

        Map<String, Object> notification = Map.of("notificationType", "REFUND", "notificationUUID", "u-1", "signedDate", now,
                "data", Map.of("signedTransactionInfo", chain.sign(with(transaction, "revocationDate", now + 5))));
        assertThat(apple.verifyNotification(body(chain.sign(notification)), null)).containsExactly(
                new StoreNotification(StoreNotification.Kind.REFUND, "u-1", "2000", Instant.ofEpochMilli(now + 5)));
        assertThat(apple.verifyNotification(body(chain.sign(with(notification, "notificationType", "REFUND_DECLINED"))), null)).isEmpty();
        assertThat(error(() -> apple.verifyNotification(body("a.b.c"), null))).isInstanceOf(DomainError.Unauthenticated.class);
    }

    private static String body(String signed) {
        return Jws.JSON.writeValueAsString(Map.of("signedPayload", signed));
    }

    @FunctionalInterface
    private interface Checked<T> {
        T get() throws Exception;
    }

    private static <T> T unchecked(Checked<T> work) {
        try {
            return work.get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static X509Certificate rootOf(Chain chain) {
        return unchecked(chain::root);
    }

    private static String sign(Chain chain, Map<String, ?> payload) {
        return unchecked(() -> chain.sign(payload));
    }

    // ---------------------------------------------------------------- Google

    @Test
    void google() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair account = generator.generateKeyPair();
        KeyPair pusher = generator.generateKeyPair();
        Clock clock = Clock.fixed(Instant.parse("2027-01-15T12:00:00Z"), ZoneOffset.UTC);
        AtomicInteger tokens = new AtomicInteger();
        Map<String, String> purchases = new HashMap<>();
        purchases.put("good", """
                {"purchaseState":0,"orderId":"GPA.1","purchaseTimeMillis":"1800000000000","quantity":3,"obfuscatedExternalAccountId":"%s"}
                """.formatted(PLAYER.value()));
        purchases.put("pending", "{\"purchaseState\":2}");
        purchases.put("canceled", "{\"purchaseState\":1}");
        purchases.put("test", "{\"purchaseState\":0,\"purchaseType\":0,\"orderId\":\"GPA.2\",\"purchaseTimeMillis\":\"1\"}");

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status = 200;
            String answer;
            if (path.equals("/token")) {
                tokens.incrementAndGet();
                String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Jws assertion = Jws.parse(form.substring(form.indexOf("assertion=") + 10));
                boolean ok = unchecked(() -> assertion.signedBy(account.getPublic(), "RS256"));
                status = ok ? 200 : 401;
                answer = "{\"access_token\":\"at\",\"expires_in\":3600}";
            } else if (path.equals("/keys")) {
                RSAPublicKey key = (RSAPublicKey) pusher.getPublic();
                answer = Jws.JSON.writeValueAsString(Map.of("keys", List.of(Map.of("kty", "RSA", "kid", "k1",
                        "n", encode(key.getModulus().toByteArray()), "e", encode(key.getPublicExponent().toByteArray())))));
            } else {
                String token = path.substring(path.lastIndexOf('/') + 1);
                boolean authorized = "Bearer at".equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        && path.startsWith("/androidpublisher/v3/applications/com.example/purchases/products/gems/tokens/");
                status = !authorized ? 403 : purchases.containsKey(token) ? 200 : token.equals("down") ? 500 : 404;
                answer = purchases.getOrDefault(token, "{}");
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            URI base = URI.create("http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort());
            String keyFile = Jws.JSON.writeValueAsString(Map.of("client_email", "sa@example", "token_uri", base + "/token", "private_key",
                    "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(account.getPrivate().getEncoded())
                            + "\n-----END PRIVATE KEY-----\n"));
            GoogleVerifier google = new GoogleVerifier(new GoogleVerifier.Settings("com.example", keyFile, "https://game/push", "push@example",
                    false), new GoogleVerifier.Endpoints(base, base.resolve("/keys")), clock);

            assertThat(google.verifyReceipt(receipt("good"))).isEqualTo(new VerifiedPurchase("GPA.1", "gems", 3,
                    Instant.ofEpochMilli(1_800_000_000_000L), null, PLAYER, false));
            assertThat(error(() -> google.verifyReceipt(receipt("pending")))).isInstanceOf(DomainError.Conflict.class);
            assertThat(error(() -> google.verifyReceipt(receipt("canceled")))).isInstanceOf(DomainError.Validation.class);
            assertThat(error(() -> google.verifyReceipt(receipt("test"))).message()).contains("test purchases");
            assertThat(error(() -> google.verifyReceipt(receipt("unknown")))).isInstanceOf(DomainError.Validation.class);
            assertThat(error(() -> google.verifyReceipt(receipt("down")))).isInstanceOf(DomainError.Unavailable.class);
            assertThat(error(() -> google.verifyReceipt("nonsense"))).isInstanceOf(DomainError.Validation.class);
            assertThat(tokens).as("the access token is reused").hasValue(1);

            String data = """
                    {"packageName":"com.example","eventTimeMillis":"1800000000001",
                     "voidedPurchaseNotification":{"purchaseToken":"good","orderId":"GPA.1","productType":2,"refundType":1}}
                    """;
            Map<String, Object> claims = Map.of("iss", "https://accounts.google.com", "aud", "https://game/push", "email", "push@example",
                    "email_verified", true, "exp", clock.instant().getEpochSecond() + 600);
            assertThat(google.verifyNotification(push(data), bearer(claims, pusher))).containsExactly(
                    new StoreNotification(StoreNotification.Kind.REFUND, "m1", "GPA.1", Instant.ofEpochMilli(1_800_000_000_001L)));
            assertThat(google.verifyNotification(push(data.replace("\"refundType\":1", "\"refundType\":2")), bearer(claims, pusher)))
                    .extracting(StoreNotification::kind).containsExactly(StoreNotification.Kind.PARTIAL_REFUND);
            assertThat(google.verifyNotification(push("{\"packageName\":\"com.example\",\"testNotification\":{}}"), bearer(claims, pusher))).isEmpty();

            assertThat(error(() -> google.verifyNotification(push(data), null))).isInstanceOf(DomainError.Unauthenticated.class);
            assertThat(error(() -> google.verifyNotification(push(data), bearer(claims, account)))).isInstanceOf(DomainError.Unauthenticated.class);
            for (Map.Entry<String, Object> wrong : Map.<String, Object>of("aud", "https://other", "email", "x@example", "iss", "me",
                    "exp", clock.instant().getEpochSecond() - 600).entrySet()) {
                assertThat(error(() -> google.verifyNotification(push(data), bearer(with(claims, wrong.getKey(), wrong.getValue()), pusher))))
                        .as(wrong.getKey()).isInstanceOf(DomainError.Unauthenticated.class);
            }
        } finally {
            server.stop(0);
        }
    }

    private static String receipt(String token) {
        return "{\"productId\":\"gems\",\"purchaseToken\":\"" + token + "\"}";
    }

    private static String push(String data) {
        return Jws.JSON.writeValueAsString(Map.of("message", Map.of("messageId", "m1",
                "data", Base64.getEncoder().encodeToString(data.getBytes(StandardCharsets.UTF_8)))));
    }

    private static String bearer(Map<String, ?> claims, KeyPair key) {
        return "Bearer " + unchecked(() -> jws(Map.of("alg", "RS256", "kid", "k1"), claims, key.getPrivate(), "SHA256withRSA"));
    }

    // ---------------------------------------------------------------- web and shared

    @Test
    void web() {
        WebVerifier web = new WebVerifier("0123456789abcdef0123456789abcdef");
        String json = "{\"type\":\"purchase\",\"transaction_id\":\"w1\",\"product\":\"gems\",\"account\":\"" + PLAYER.value()
                + "\",\"at\":\"2027-01-15T12:00:00Z\",\"price_minor\":99,\"currency\":\"EUR\"}";
        assertThat(web.verifyReceipt(web.sign(json))).isEqualTo(new VerifiedPurchase("w1", "gems", 1,
                Instant.parse("2027-01-15T12:00:00Z"), Money.of(99, "EUR"), PLAYER, false));
        assertThat(error(() -> web.verifyReceipt(new WebVerifier("another secret, also 32 characters").sign(json))).message())
                .contains("signature");
        assertThat(error(() -> web.verifyReceipt(web.sign(json.replace("purchase", "refund")))).message()).contains("not a purchase");

        String refund = "{\"type\":\"chargeback\",\"id\":\"n1\",\"transaction_id\":\"w1\",\"at\":\"2027-01-16T12:00:00Z\"}";
        assertThat(web.verifyNotification(web.sign(refund), null)).containsExactly(new StoreNotification(
                StoreNotification.Kind.CHARGEBACK, "n1", "w1", Instant.parse("2027-01-16T12:00:00Z")));
        assertThat(error(() -> web.verifyNotification(refund, null))).isInstanceOf(DomainError.Unauthenticated.class);
        assertThatIllegalArgumentException().isThrownBy(() -> new WebVerifier("short"));
    }

    @Test
    void accountTokensAndPlatforms() {
        assertThat(AccountToken.parse(AccountToken.uuid(PLAYER).toString())).isEqualTo(PLAYER);
        assertThat(AccountToken.parse(Long.toString(PLAYER.value()))).isEqualTo(PLAYER);
        assertThat(AccountToken.parse("1b4e28ba-2fa1-41d2-883f-0016d3cca427")).as("a token of the game's own").isNull();
        assertThat(AccountToken.parse("")).isNull();

        StoreVerifiers none = new StoreVerifiers(List.of());
        assertThat(error(() -> none.of("apple"))).isInstanceOf(DomainError.NotFound.class);
    }
}
