package org.opengacha.server.events;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where events go, under {@code opengacha.events}. They are always recorded; without a receiver
 * they can only be seen in the admin API and the console.
 *
 * @param interval how often this server delivers events; 5 seconds if omitted, 0 to leave it to
 *     other servers
 * @param retention how long delivered events are kept; 30 days if omitted. Audit events are kept for good
 * @param log writes every event to the log as JSON
 * @param webhooks receivers over HTTP, by name. A name stores the receiver's progress, so renaming
 *     one starts it anew
 */
@ConfigurationProperties("opengacha.events")
record EventsProperties(@Nullable Duration interval, @Nullable Duration retention, @Nullable Boolean log, @Nullable Map<String, Webhook> webhooks) {

    /**
     * @param url receives {@code POST} requests with batches of events
     * @param secret signs them; at least 32 characters
     * @param types the event types it wants; all if omitted
     * @param timeout how long an answer may take; 10 seconds if omitted, at most 1 minute
     */
    record Webhook(@Nullable URI url, @Nullable String secret, @Nullable List<String> types, @Nullable Duration timeout) {
        @Override
        public String toString() {
            return "Webhook[url=" + url + ", types=" + types + "]"; // never the secret
        }
    }

    Duration deliveryInterval() {
        return interval == null ? Duration.ofSeconds(5) : interval;
    }

    Duration keep() {
        Duration keep = retention == null ? Duration.ofDays(30) : retention;
        if (keep.isNegative()) {
            throw new IllegalStateException("opengacha.events.retention must not be negative");
        }
        return keep;
    }
}
