package org.opengacha.server.monitoring;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.MultiGauge.Row;
import io.micrometer.core.instrument.Tags;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.opengacha.admin.Backlog;
import org.opengacha.admin.RateMonitor;
import org.opengacha.audit.EventLog;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.wallet.Reconciliation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Measures what no single request can see, as metrics, and logs an error when it is wrong:
 * {@code opengacha.overdue}, {@code opengacha.events.waiting}, {@code opengacha.rates.deviation},
 * {@code opengacha.reconciliation.mismatches}.
 */
public final class Monitoring {

    private static final Logger LOG = LoggerFactory.getLogger(Monitoring.class);
    private static final int LOGGED_MISMATCHES = 20;

    private final TransactionRunner runner;
    private final Clock clock;
    private final Backlog backlog;
    private final EventLog events;
    private final RateMonitor rates;
    private final Reconciliation reconciliation;
    private final Duration rateWindow;
    private final double rateAlert;
    private final MultiGauge overdue;
    private final MultiGauge waiting;
    private final MultiGauge waitingSeconds;
    private final MultiGauge deviation;
    private final MultiGauge mismatches;
    private final AtomicReference<List<RateMonitor.Line>> lastRates = new AtomicReference<>(List.of());

    Monitoring(TransactionRunner runner, Clock clock, Backlog backlog, EventLog events, RateMonitor rates, Reconciliation reconciliation,
            Duration rateWindow, double rateAlert, MeterRegistry metrics) {
        this.runner = runner;
        this.clock = clock;
        this.backlog = backlog;
        this.events = events;
        this.rates = rates;
        this.reconciliation = reconciliation;
        this.rateWindow = rateWindow;
        this.rateAlert = rateAlert;
        overdue = MultiGauge.builder("opengacha.overdue").description("Work a background job should have done by now").register(metrics);
        waiting = MultiGauge.builder("opengacha.events.waiting").description("Events not delivered yet").register(metrics);
        waitingSeconds = MultiGauge.builder("opengacha.events.waiting.age").baseUnit("seconds")
                .description("Age of the oldest event not delivered yet").register(metrics);
        deviation = MultiGauge.builder("opengacha.rates.deviation")
                .description("Pulls of a rarity against their odds, in standard deviations").register(metrics);
        mismatches = MultiGauge.builder("opengacha.reconciliation.mismatches")
                .description("Balances that disagree with the ledger or the lots").register(metrics);
    }

    /** Measures the queues. */
    public void measure() {
        Instant now = clock.instant();
        overdue.register(runner.inTransaction(dsl -> backlog.overdue(dsl, now)).entrySet().stream()
                .<Row<?>>map(entry -> Row.of(Tags.of("work", entry.getKey()), entry.getValue())).toList(), true);
        List<EventLog.SinkStatus> sinks = runner.inTransaction(events::sinks);
        waiting.register(sinks.stream().<Row<?>>map(sink -> Row.of(Tags.of("sink", sink.sink()), sink.waiting())).toList(), true);
        waitingSeconds.register(sinks.stream().<Row<?>>map(sink -> Row.of(Tags.of("sink", sink.sink()),
                sink.oldestWaiting() == null ? 0 : Math.max(0, Duration.between(sink.oldestWaiting(), now).toSeconds()))).toList(), true);
    }

    /** Compares recent pulls with their odds. */
    public List<RateMonitor.Line> checkRates() {
        List<RateMonitor.Line> lines = runner.inTransaction(dsl -> rates.check(dsl, clock.instant().minus(rateWindow)));
        deviation.register(lines.stream().<Row<?>>map(line -> Row.of(Tags.of("rate_table", line.table().toString(), "rarity",
                String.valueOf(line.rarity())), line.deviation())).toList(), true);
        for (RateMonitor.Line line : lines) {
            if (Math.abs(line.deviation()) >= rateAlert) {
                LOG.error("Rate table {} gave rarity {} {} times in {} pulls; its odds predict {}", line.table(), line.rarity(), line.hits(),
                        line.pulls(), Math.round(line.expected()));
            }
        }
        lastRates.set(lines);
        return lines;
    }

    /** What {@link #checkRates} last found on this server. */
    public List<RateMonitor.Line> lastRates() {
        return lastRates.get();
    }

    /** Compares every balance with its lots and the ledger. Reads the whole ledger. */
    public List<Reconciliation.Mismatch> reconcile() {
        List<Reconciliation.Mismatch> found = runner.inTransaction(reconciliation::check);
        mismatches.register(List.<Row<?>>of(Row.of(Tags.empty(), found.size())), true);
        if (found.isEmpty()) {
            LOG.info("Reconciliation: every balance matches its lots and the ledger");
        }
        found.stream().limit(LOGGED_MISMATCHES).forEach(m -> LOG.error("Player {} has {} {} by balance, {} by lots and {} by ledger", m.player(),
                m.balance(), m.currency(), m.lots(), m.ledger()));
        if (found.size() > LOGGED_MISMATCHES) {
            LOG.error("Reconciliation: {} mismatches in all", found.size());
        }
        return found;
    }
}
