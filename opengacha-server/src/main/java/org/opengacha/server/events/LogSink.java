package org.opengacha.server.events;

import java.time.Duration;
import java.util.List;
import org.opengacha.audit.Event;
import org.opengacha.audit.EventSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/** Writes events to the log {@code opengacha.events}, one JSON object per line, for a log shipper to pick up. */
final class LogSink implements EventSink {

    private static final Logger LOG = LoggerFactory.getLogger("opengacha.events");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Override
    public String name() {
        return "log";
    }

    @Override
    public Duration timeout() {
        return Duration.ofSeconds(10);
    }

    @Override
    public void deliver(List<Event> events) {
        events.forEach(event -> LOG.info("{}", JSON.writeValueAsString(event.json())));
    }
}
