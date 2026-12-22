package org.opengacha.server.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.opengacha.audit.Event;

class WebhookSinkTest {

    private static final String SECRET = "a-webhook-secret-for-tests-only-32";
    private static final Instant AT = Instant.parse("2027-01-15T00:00:00Z");

    @Test
    void signsWhatItSendsAndInsistsOnSuccess() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<String> signature = new AtomicReference<>();
        int[] status = {204};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/events", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            signature.set(exchange.getRequestHeaders().getFirst("X-OpenGacha-Signature"));
            exchange.sendResponseHeaders(status[0], -1);
            exchange.close();
        });
        server.start();
        try {
            WebhookSink sink = sink("http://127.0.0.1:" + server.getAddress().getPort() + "/events", SECRET);
            Event event = new Event(7, 3L, "pulls_made", null, null, null, false, null, "{\"n\":1}", AT);
            sink.deliver(List.of(event));
            assertThat(body.get()).isEqualTo("{\"events\":[{\"id\":7,\"position\":3,\"type\":\"pulls_made\",\"at\":\"2027-01-15T00:00:00Z\",\"data\":{\"n\":1}}]}");
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String t = String.valueOf(AT.getEpochSecond());
            assertThat(signature.get()).isEqualTo("t=" + t + ",v1="
                    + HexFormat.of().formatHex(mac.doFinal((t + "." + body.get()).getBytes(StandardCharsets.UTF_8))));
            for (int refused : new int[] {500, 302, 404}) {
                status[0] = refused;
                assertThatThrownBy(() -> sink.deliver(List.of(event))).hasMessageContaining(String.valueOf(refused));
            }
            assertThat(sink.accepts("pulls_made")).isTrue();
            assertThat(sink.accepts("mail_sent")).isFalse();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void wrongSettings() {
        assertThatIllegalStateException().isThrownBy(() -> sink("ftp://example.test", SECRET)).withMessageContaining("url");
        assertThatIllegalStateException().isThrownBy(() -> sink("https://example.test", "short")).withMessageContaining("secret");
    }

    private static WebhookSink sink(String url, String secret) {
        return new WebhookSink("test", new EventsProperties.Webhook(URI.create(url), secret, List.of("pulls_made"), null), Clock.fixed(AT, ZoneOffset.UTC));
    }
}
