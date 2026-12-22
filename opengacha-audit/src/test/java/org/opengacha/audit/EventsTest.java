package org.opengacha.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.opengacha.persistence.jooq.Tables.EVENT;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.value.Amount;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.TestData;

@PersistenceTest
class EventsTest {

    private static final Instant START = Instant.parse("2027-01-15T00:00:00Z");

    private TransactionRunner runner;
    private MutableClock clock;
    private PlayerId player;
    private EventPublisher publisher;
    private final EventLog log = new EventLog();
    private final Collector sink = new Collector("test");

    /** Remembers what it got; fails while told to. */
    private static final class Collector implements EventSink {
        final String name;
        final List<String> types = new ArrayList<>();
        boolean broken;

        Collector(String name) {
            this.name = name;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public boolean accepts(String type) {
            return !type.equals("noise");
        }

        @Override
        public void deliver(List<Event> events) throws Exception {
            if (broken) {
                throw new java.io.IOException("no route");
            }
            events.forEach(event -> types.add(event.type()));
        }
    }

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        this.clock = clock;
        clock.set(START);
        player = data.player();
        publisher = new EventPublisher(runner, clock, Duration.ofMinutes(3));
        publisher.deliver(sink, 10); // registers it
    }

    private void record(String type) {
        runner.inPlayerTransaction(player, tx -> {
            Events.of(clock, type).player(tx).record(tx.dsl());
            return null;
        });
    }

    private void audit(String type) {
        runner.inTransaction(dsl -> {
            Events.of(clock, type).audit(new Actor("alice")).record(dsl);
            return null;
        });
    }

    private List<Event> events() {
        return runner.inTransaction(dsl -> log.find(dsl, EventLog.Filter.ALL, 100));
    }

    @Test
    void anEventIsPartOfItsTransaction() {
        assertThatThrownBy(() -> runner.inTransaction(dsl -> {
            Events.of(clock, "lost").record(dsl);
            throw new IllegalStateException("rolled back");
        })).isInstanceOf(IllegalStateException.class);
        runner.inPlayerTransaction(player, tx -> {
            Events.of(clock, "kept").player(tx).ref("r1").with("amount", new Amount(5)).with("nothing", null)
                    .with("lines", List.of(Events.map("a", 1, "b", null))).record(tx.dsl());
            return null;
        });
        assertThat(events()).singleElement().satisfies(event -> {
            assertThat(event.data()).isEqualTo("{\"amount\":5,\"lines\":[{\"a\":1}]}");
            assertThat(event.position()).isNull();
            assertThat(event.json()).containsEntry("player_id", String.valueOf(player.value())).containsEntry("ref", "r1").doesNotContainKey("actor");
        });
    }

    @Test
    void eventsArriveOnceAndInOrder() {
        record("one");
        record("noise");
        audit("two");
        assertThat(publisher.deliver(sink, 10)).as("no positions yet").isZero();
        assertThat(publisher.sequence(100)).containsOnlyKeys("one", "noise", "two");
        assertThat(publisher.sequence(100)).as("each is counted once").isEmpty();
        assertThat(publisher.deliver(sink, 2)).isEqualTo(2);
        assertThat(publisher.deliver(sink, 2)).isEqualTo(1);
        assertThat(publisher.deliver(sink, 2)).isZero();
        assertThat(sink.types).containsExactly("one", "two");
    }

    @Test
    void anEventThatCommitsLateIsNotSkipped() throws Exception {
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch delivered = new CountDownLatch(1);
        Thread slow = Thread.ofVirtual().start(() -> runner.inTransaction(dsl -> {
            Events.of(clock, "slow").record(dsl); // takes the lower ID, commits later
            written.countDown();
            try {
                delivered.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return null;
        }));
        assertThat(written.await(10, TimeUnit.SECONDS)).isTrue();
        record("fast");
        publisher.sequence(100);
        publisher.deliver(sink, 10);
        assertThat(sink.types).containsExactly("fast");
        delivered.countDown();
        slow.join();
        publisher.sequence(100);
        publisher.deliver(sink, 10);
        assertThat(sink.types).containsExactly("fast", "slow");
    }

    @Test
    void aBrokenSinkIsTriedAgainAndHoldsNobodyUp() {
        Collector other = new Collector("other");
        publisher.deliver(other, 10);
        sink.broken = true;
        record("one");
        publisher.sequence(100);
        assertThat(publisher.deliver(sink, 10)).isZero();
        assertThat(publisher.deliver(other, 10)).isEqualTo(1);
        List<EventLog.SinkStatus> sinks = runner.inTransaction(log::sinks);
        assertThat(sinks).filteredOn(s -> s.sink().equals("test")).singleElement().satisfies(s -> {
            assertThat(s.failures()).isEqualTo(1);
            assertThat(s.waiting()).isEqualTo(1);
            assertThat(s.oldestWaiting()).isEqualTo(START);
            assertThat(s.lastError()).contains("no route");
        });

        sink.broken = false;
        assertThat(publisher.deliver(sink, 10)).as("not at once").isZero();
        clock.set(START.plusSeconds(1));
        assertThat(publisher.deliver(sink, 10)).isEqualTo(1);
        assertThat(sink.types).containsExactly("one");
    }

    @Test
    void onlyOneServerDeliversAtATime() {
        record("one");
        publisher.sequence(100);
        int[] nested = {-1};
        EventSink slow = new EventSink() {
            @Override
            public String name() {
                return "test";
            }

            @Override
            public void deliver(List<Event> events) {
                nested[0] = publisher.deliver(sink, 10); // another server, meanwhile
            }
        };
        assertThat(publisher.deliver(slow, 10)).isEqualTo(1);
        assertThat(nested[0]).isZero();
        assertThat(sink.types).isEmpty();
    }

    @Test
    void aNewSinkStartsNow() {
        record("before");
        publisher.sequence(100);
        Collector late = new Collector("late");
        publisher.deliver(late, 10);
        record("after");
        publisher.sequence(100);
        publisher.deliver(late, 10);
        assertThat(late.types).containsExactly("after");
    }

    @Test
    void oldEventsGoOnceDeliveredButAuditStays() {
        record("one");
        audit("two");
        publisher.sequence(100);
        clock.set(START.plus(Duration.ofDays(31)));
        assertThat(publisher.purge(List.of("test"), Duration.ofDays(30), 100)).as("not delivered yet").isZero();
        assertThat(publisher.purge(List.of("test", "unknown"), Duration.ofDays(30), 100)).isZero();
        publisher.deliver(sink, 10);
        assertThat(publisher.purge(List.of("test"), Duration.ofDays(30), 100)).isEqualTo(1);
        assertThat(events()).extracting(Event::type).containsExactly("two");
        assertThatThrownBy(() -> runner.inTransaction(dsl -> dsl.deleteFrom(EVENT).execute())).hasStackTraceContaining("are kept");
        assertThatThrownBy(() -> runner.inTransaction(dsl -> dsl.update(EVENT).set(EVENT.TYPE, "x").execute())).hasStackTraceContaining("cannot change");
    }
}
