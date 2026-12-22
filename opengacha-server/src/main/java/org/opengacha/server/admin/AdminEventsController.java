package org.opengacha.server.admin;

import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Event;
import org.opengacha.audit.EventLog;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.admin.AdminApi.EventsResponse;
import org.opengacha.server.admin.AdminApi.Me;
import org.opengacha.server.admin.AdminApi.Rate;
import org.opengacha.server.admin.AdminApi.RatesResponse;
import org.opengacha.server.admin.AdminApi.Sink;
import org.opengacha.server.admin.AdminApi.SinksResponse;
import org.opengacha.server.monitoring.Monitoring;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Who is calling, what happened, and how the server is doing. */
@RestController
@RequestMapping("/admin")
class AdminEventsController {

    private final TransactionRunner transactions;
    private final EventLog events;
    private final Monitoring monitoring;
    private final AdminProperties properties;

    AdminEventsController(TransactionRunner transactions, EventLog events, Monitoring monitoring, AdminProperties properties) {
        this.transactions = transactions;
        this.events = events;
        this.monitoring = monitoring;
        this.properties = properties;
    }

    @GetMapping("/me")
    Me me() {
        AuthenticatedAdmin admin = AuthenticatedAdmin.current();
        return new Me(admin.actor().id(), Arrays.stream(AdminRole.values()).filter(admin.roles()::contains).map(AdminApi::lower).toList(),
                properties.limits(admin.roles()).perDay());
    }

    /** Newest first. {@code before} is the ID of the last event of the page before. */
    @GetMapping("/events")
    EventsResponse events(@RequestParam(name = "player_id", required = false) @Nullable String player,
            @RequestParam(required = false) @Nullable String type, @RequestParam(required = false) @Nullable String actor,
            @RequestParam(defaultValue = "false") boolean audit, @RequestParam(required = false) @Nullable Long before,
            @RequestParam(defaultValue = "100") int limit) {
        EventLog.Filter filter = new EventLog.Filter(player == null ? null : AdminPlayersController.playerId(player), type, actor, audit, before);
        int max = AdminPlayersController.limit(limit);
        List<Event> found = transactions.inTransaction(dsl -> events.find(dsl, filter, max));
        return new EventsResponse(found.stream().map(Event::json).toList());
    }

    /** The receivers of events, and how far behind they are. */
    @GetMapping("/events/sinks")
    SinksResponse sinks() {
        return new SinksResponse(transactions.inTransaction(events::sinks).stream().map(Sink::of).toList());
    }

    /** Recent pulls against their odds, as this server last measured them. */
    @GetMapping("/rates")
    RatesResponse rates() {
        return new RatesResponse(monitoring.lastRates().stream().map(Rate::of).toList());
    }
}
