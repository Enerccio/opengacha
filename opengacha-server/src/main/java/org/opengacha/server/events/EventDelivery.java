package org.opengacha.server.events;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.opengacha.audit.EventPublisher;
import org.opengacha.audit.EventSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One round of event work: put new events in order and count them ({@code opengacha.events} by
 * type), deliver them, and delete old ones.
 */
public final class EventDelivery {

    private static final Logger LOG = LoggerFactory.getLogger(EventDelivery.class);
    private static final int BATCH = 500;
    private static final int SEQUENCE_BATCH = 5_000;

    private final EventPublisher publisher;
    private final List<EventSink> sinks;
    private final Duration retention;
    private final MeterRegistry metrics;

    EventDelivery(EventPublisher publisher, List<EventSink> sinks, Duration retention, MeterRegistry metrics) {
        this.publisher = publisher;
        this.sinks = List.copyOf(sinks);
        this.retention = retention;
        this.metrics = metrics;
    }

    /** Puts events recorded since the last round in order. */
    public void sequence() {
        Map<String, Integer> counts;
        do {
            counts = publisher.sequence(SEQUENCE_BATCH);
            counts.forEach((type, count) -> metrics.counter("opengacha.events", "type", type).increment(count));
        } while (counts.values().stream().mapToInt(Integer::intValue).sum() == SEQUENCE_BATCH);
    }

    /** Delivers to every sink until it has everything; one that fails does not hold up the others. */
    public void deliver() {
        for (EventSink sink : sinks) {
            try {
                while (publisher.deliver(sink, BATCH) == BATCH) {
                    // more to come
                }
            } catch (RuntimeException e) {
                LOG.error("Delivering events to {} failed; it will be retried", sink.name(), e);
            }
        }
    }

    public void purge() {
        List<String> names = sinks.stream().map(EventSink::name).toList();
        int total = 0;
        int deleted;
        do {
            deleted = publisher.purge(names, retention, SEQUENCE_BATCH);
            total += deleted;
        } while (deleted == SEQUENCE_BATCH);
        if (total > 0) {
            LOG.info("Deleted {} events older than {}", total, retention);
        }
    }
}
