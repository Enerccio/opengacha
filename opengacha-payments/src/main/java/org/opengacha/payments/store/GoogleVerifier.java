package org.opengacha.payments.store;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.wallet.Platform;
import tools.jackson.databind.JsonNode;

/**
 * Google Play. The receipt is the purchase's original JSON ({@code Purchase.getOriginalJson()});
 * only its product ID and purchase token are used, to ask the Play Developer API about the
 * purchase as a service account. Notifications are Real-time developer notifications pushed by
 * Pub/Sub with an authenticated push subscription.
 *
 * <p>The client must consume the purchase after the server has credited it: Google refunds
 * purchases nobody acknowledges within three days.
 */
public final class GoogleVerifier implements StoreVerifier {

    private static final String SCOPE = "https://www.googleapis.com/auth/androidpublisher";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Duration KEYS_TTL = Duration.ofHours(1);
    private static final Duration KEYS_RETRY = Duration.ofMinutes(1);
    private static final long SKEW_SECONDS = 60;

    /**
     * @param packageName the app's package name
     * @param serviceAccount the service account key file's JSON
     * @param pushAudience the audience the push subscription's tokens carry; null to refuse all
     *     notifications
     * @param pushEmail the service account the push subscription authenticates as
     * @param allowTest accepts purchases by license testers, which cost nothing
     */
    public record Settings(String packageName, String serviceAccount, @Nullable String pushAudience,
            @Nullable String pushEmail, boolean allowTest) {
        public Settings {
            Objects.requireNonNull(packageName, "packageName");
            Objects.requireNonNull(serviceAccount, "serviceAccount");
            if ((pushAudience == null) != (pushEmail == null)) {
                throw new IllegalArgumentException("Set both the push audience and the push email, or neither");
            }
        }

        @Override
        public String toString() {
            return "Settings[" + packageName + "]"; // never the key
        }
    }

    /** Where Google is; tests put a stand-in there. */
    record Endpoints(URI api, URI keys) {
        static final Endpoints GOOGLE = new Endpoints(URI.create("https://androidpublisher.googleapis.com"),
                URI.create("https://www.googleapis.com/oauth2/v3/certs"));
    }

    private record AccessToken(String value, Instant refreshAt) {}

    private record Keys(Map<String, PublicKey> byId, Instant fetchedAt) {}

    private final Settings settings;
    private final Endpoints endpoints;
    private final Clock clock;
    private final HttpClient http;
    private final String clientEmail;
    private final URI tokenUri;
    private final PrivateKey key;
    private volatile @Nullable AccessToken token;
    private volatile @Nullable Keys keys;

    public GoogleVerifier(Settings settings, Clock clock) {
        this(settings, Endpoints.GOOGLE, clock);
    }

    GoogleVerifier(Settings settings, Endpoints endpoints, Clock clock) {
        this.settings = settings;
        this.endpoints = endpoints;
        this.clock = clock;
        this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
        try {
            JsonNode account = Jws.json(settings.serviceAccount().getBytes(StandardCharsets.UTF_8));
            this.clientEmail = Jws.required(account, "client_email");
            this.tokenUri = URI.create(Jws.required(account, "token_uri"));
            byte[] der = Base64.getMimeDecoder().decode(Jws.required(account, "private_key")
                    .replaceAll("-----(BEGIN|END) PRIVATE KEY-----", ""));
            this.key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw new IllegalArgumentException("Not a Google service account key file"); // no cause: it could quote the key
        }
    }

    @Override
    public Platform platform() {
        return Platform.GOOGLE;
    }

    // ---------------------------------------------------------------- receipts

    @Override
    public VerifiedPurchase verifyReceipt(String receipt) {
        String productId;
        String purchaseToken;
        try {
            JsonNode sent = Jws.json(receipt.getBytes(StandardCharsets.UTF_8));
            productId = Jws.required(sent, "productId");
            purchaseToken = Jws.required(sent, "purchaseToken");
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
        HttpResponse<String> response = send(HttpRequest.newBuilder(endpoints.api().resolve(
                        "/androidpublisher/v3/applications/" + encode(settings.packageName()) + "/purchases/products/"
                                + encode(productId) + "/tokens/" + encode(purchaseToken)))
                .header("Authorization", "Bearer " + accessToken()));
        if (response.statusCode() == 400 || response.statusCode() == 404 || response.statusCode() == 410) {
            throw invalid("Google does not know it");
        }
        if (response.statusCode() != 200) {
            throw unavailable("it answered " + response.statusCode());
        }
        try {
            JsonNode purchase = Jws.json(response.body().getBytes(StandardCharsets.UTF_8));
            switch (Jws.text(purchase, "purchaseState")) {
                case "0" -> { /* purchased */ }
                case "2" -> throw new DomainException(new DomainError.Conflict("The payment is still pending"));
                default -> throw invalid("it was canceled");
            }
            boolean test = "0".equals(Jws.text(purchase, "purchaseType"));
            if (test && !settings.allowTest()) {
                throw invalid("test purchases are not accepted here");
            }
            return new VerifiedPurchase(Jws.required(purchase, "orderId"), productId, Jws.quantity(purchase),
                    Jws.millis(purchase, "purchaseTimeMillis"), null, // this API does not report the price
                    AccountToken.parse(Jws.text(purchase, "obfuscatedExternalAccountId")), test);
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
    }

    /** An OAuth access token for the service account, kept until shortly before it expires. */
    private String accessToken() {
        AccessToken current = token;
        Instant now = clock.instant();
        if (current != null && now.isBefore(current.refreshAt())) {
            return current.value();
        }
        String assertion;
        try {
            String unsigned = part(Map.of("alg", "RS256", "typ", "JWT")) + "." + part(Map.of("iss", clientEmail, "scope", SCOPE,
                    "aud", tokenUri.toString(), "iat", now.getEpochSecond(), "exp", now.getEpochSecond() + 3600));
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(key);
            signature.update(unsigned.getBytes(StandardCharsets.US_ASCII));
            assertion = unsigned + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot sign with the Google service account key", e);
        }
        HttpResponse<String> response = send(HttpRequest.newBuilder(tokenUri)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=" + encode("urn:ietf:params:oauth:grant-type:jwt-bearer")
                        + "&assertion=" + assertion)));
        if (response.statusCode() != 200) {
            throw unavailable("it refused the service account (" + response.statusCode() + ")");
        }
        try {
            JsonNode body = Jws.json(response.body().getBytes(StandardCharsets.UTF_8));
            String value = Jws.required(body, "access_token");
            long lifetime = Long.parseLong(Jws.required(body, "expires_in"));
            token = new AccessToken(value, now.plusSeconds(Math.max(0, lifetime - 5 * SKEW_SECONDS)));
            return value;
        } catch (IllegalArgumentException e) {
            throw unavailable("its token answer made no sense");
        }
    }

    // ---------------------------------------------------------------- notifications

    @Override
    public List<StoreNotification> verifyNotification(String body, @Nullable String authorization) {
        authenticate(authorization);
        try {
            JsonNode message = Jws.json(body.getBytes(StandardCharsets.UTF_8)).get("message");
            if (message == null) {
                throw new IllegalArgumentException("'message' is missing");
            }
            JsonNode data = Jws.json(Base64.getDecoder().decode(Jws.required(message, "data")));
            JsonNode voided = data.get("voidedPurchaseNotification");
            if (voided == null || !settings.packageName().equals(Jws.text(data, "packageName"))
                    || !"2".equals(Jws.text(voided, "productType"))) { // 2: one-time products
                return List.of();
            }
            boolean partial = "2".equals(Jws.text(voided, "refundType"));
            return List.of(new StoreNotification(
                    partial ? StoreNotification.Kind.PARTIAL_REFUND : StoreNotification.Kind.REFUND,
                    Jws.required(message, "messageId"), Jws.required(voided, "orderId"), Jws.millis(data, "eventTimeMillis")));
        } catch (IllegalArgumentException e) {
            throw new DomainException(new DomainError.Validation("body", "Not a Google Play notification: " + e.getMessage()));
        }
    }

    /** Pub/Sub signs a token for each push, as the service account the subscription names. */
    private void authenticate(@Nullable String authorization) {
        if (settings.pushAudience() == null) {
            throw unauthenticated("notifications are not configured");
        }
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw unauthenticated("no bearer token");
        }
        try {
            Jws jws = Jws.parse(authorization.substring(7));
            PublicKey signer = signingKey(Jws.text(jws.header(), "kid"));
            if (signer == null || !jws.signedBy(signer, "RS256")) {
                throw unauthenticated("Google did not sign its token");
            }
            JsonNode claims = jws.payload();
            long now = clock.instant().getEpochSecond();
            if (!Set.of("https://accounts.google.com", "accounts.google.com").contains(Jws.text(claims, "iss"))
                    || !settings.pushAudience().equals(Jws.text(claims, "aud"))
                    || !Objects.equals(settings.pushEmail(), Jws.text(claims, "email"))
                    || !"true".equals(Jws.text(claims, "email_verified"))
                    || Long.parseLong(Jws.required(claims, "exp")) + SKEW_SECONDS < now) {
                throw unauthenticated("its token is not for this server, or expired");
            }
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw unauthenticated("its token is malformed");
        }
    }

    /** Google's signing key, refetched hourly, or when an unknown one shows up (at most once a minute). */
    private @Nullable PublicKey signingKey(String id) throws GeneralSecurityException {
        Keys current = keys;
        Instant now = clock.instant();
        boolean known = current != null && current.byId().containsKey(id);
        if (current == null || current.fetchedAt().plus(known ? KEYS_TTL : KEYS_RETRY).isBefore(now)) {
            HttpResponse<String> response = send(HttpRequest.newBuilder(endpoints.keys()));
            if (response.statusCode() != 200) {
                throw unavailable("its keys answered " + response.statusCode());
            }
            Map<String, PublicKey> byId = new HashMap<>();
            JsonNode list = Jws.json(response.body().getBytes(StandardCharsets.UTF_8)).get("keys");
            if (list != null) {
                for (JsonNode jwk : list) {
                    if ("RSA".equals(Jws.text(jwk, "kty"))) {
                        byId.put(Jws.required(jwk, "kid"), KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(
                                new BigInteger(1, Jws.decode(Jws.required(jwk, "n"))), new BigInteger(1, Jws.decode(Jws.required(jwk, "e"))))));
                    }
                }
            }
            current = new Keys(Map.copyOf(byId), now);
            keys = current;
        }
        return current.byId().get(id);
    }

    // ---------------------------------------------------------------- shared

    private HttpResponse<String> send(HttpRequest.Builder request) {
        try {
            return http.send(request.timeout(TIMEOUT).build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw unavailable("no answer");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable("interrupted");
        }
    }

    private static String part(Map<String, Object> claims) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Jws.JSON.writeValueAsBytes(claims));
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static DomainException invalid(@Nullable String why) {
        return new DomainException(new DomainError.Validation("receipt", "Not a valid Google Play purchase: " + why));
    }

    private static DomainException unauthenticated(String why) {
        return new DomainException(new DomainError.Unauthenticated("Not a valid Google Play notification: " + why));
    }

    private static DomainException unavailable(String why) {
        return new DomainException(new DomainError.Unavailable("Google Play cannot be asked now: " + why));
    }
}
