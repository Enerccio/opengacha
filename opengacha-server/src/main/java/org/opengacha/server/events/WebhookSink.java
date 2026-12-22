package org.opengacha.server.events;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.opengacha.audit.Event;
import org.opengacha.audit.EventSink;
import tools.jackson.databind.json.JsonMapper;

/**
 * Posts events as {@code {"events": [...]}}. The header {@code X-OpenGacha-Signature:
 * t=<unix seconds>,v1=<hex>} carries HMAC-SHA-256 of {@code <t>.<body>} with the shared secret.
 * Any 2xx answer means they arrived; anything else, a redirect included, means they come again.
 */
final class WebhookSink implements EventSink {

    static final Duration MAX_TIMEOUT = Duration.ofMinutes(1);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final String name;
    private final URI url;
    private final byte[] secret;
    private final Set<String> types;
    private final Duration timeout;
    private final Clock clock;
    private final HttpClient http;

    WebhookSink(String name, EventsProperties.Webhook settings, Clock clock) {
        String path = "opengacha.events.webhooks." + name;
        if (settings.url() == null || !Set.of("http", "https").contains(String.valueOf(settings.url().getScheme())) || settings.url().getHost() == null) {
            throw new IllegalStateException(path + ".url must be an http or https address");
        }
        if (settings.secret() == null || settings.secret().length() < 32) {
            throw new IllegalStateException(path + ".secret must have at least 32 characters");
        }
        this.timeout = settings.timeout() == null ? Duration.ofSeconds(10) : settings.timeout();
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalStateException(path + ".timeout must be positive and at most " + MAX_TIMEOUT);
        }
        this.name = name;
        this.url = settings.url();
        this.secret = settings.secret().getBytes(StandardCharsets.UTF_8);
        this.types = settings.types() == null ? Set.of() : Set.copyOf(settings.types());
        this.clock = clock;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public String name() {
        return "webhook:" + name;
    }

    @Override
    public Duration timeout() {
        return timeout.multipliedBy(2); // connecting and answering
    }

    @Override
    public boolean accepts(String type) {
        return types.isEmpty() || types.contains(type);
    }

    @Override
    public void deliver(List<Event> events) throws Exception {
        String body = JSON.writeValueAsString(Map.of("events", events.stream().map(Event::json).toList()));
        long at = clock.instant().getEpochSecond();
        HttpRequest request = HttpRequest.newBuilder(url).timeout(timeout)
                .header("Content-Type", "application/json")
                .header("X-OpenGacha-Signature", "t=" + at + ",v1=" + sign(at + "." + body))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() / 100 != 2) {
            throw new IOException("the webhook answered " + response.statusCode());
        }
    }

    private String sign(String text) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
    }
}
