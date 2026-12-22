package org.opengacha.console.operations;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Pre;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.renderer.ComponentRenderer;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.PermitAll;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Event;
import org.opengacha.audit.EventLog;
import org.opengacha.common.id.PlayerId;
import org.opengacha.console.ui.Actions;
import org.opengacha.console.ui.Format;
import org.opengacha.persistence.TransactionRunner;
import tools.jackson.databind.json.JsonMapper;

/** What happened, newest first, and how far the receivers of events are. */
@Route("events")
@PageTitle("Events")
@PermitAll
public class EventsView extends VerticalLayout {

    private static final int PAGE = 100;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final TransactionRunner transactions;
    private final EventLog log;
    private final TextField type = new TextField("Type");
    private final TextField player = new TextField("Player ID");
    private final TextField actor = new TextField("By");
    private final Checkbox audit = new Checkbox("Only operators' changes");
    private final Button older = new Button("Show older", click -> load(false));
    private final Grid<Event> grid = new Grid<>(Event.class, false);
    private final Grid<EventLog.SinkStatus> sinks = new Grid<>(EventLog.SinkStatus.class, false);
    private final List<Event> shown = new ArrayList<>();

    public EventsView(TransactionRunner transactions, EventLog log) {
        this.transactions = transactions;
        this.log = log;
        type.setPlaceholder("pulls_made");
        for (TextField field : List.of(type, player, actor)) {
            field.setClearButtonVisible(true);
            field.addValueChangeListener(change -> load(true));
        }
        audit.addValueChangeListener(change -> load(true));
        HorizontalLayout filter = new HorizontalLayout(type, player, actor, audit, new Button("Refresh", click -> load(true)));
        filter.setAlignItems(FlexComponent.Alignment.BASELINE);
        filter.setWrap(true);

        grid.addColumn(e -> Format.at(e.at())).setHeader("At").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(Event::type).setHeader("Type").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(e -> e.player() == null ? "" : String.valueOf(e.player().value())).setHeader("Player").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(e -> Format.orEmpty(e.actor())).setHeader("By").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(e -> Format.orEmpty(e.ref())).setHeader("About").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(Event::data).setHeader("Details");
        grid.setItemDetailsRenderer(new ComponentRenderer<>(EventsView::details));
        grid.setHeight("32rem");

        sinks.addColumn(EventLog.SinkStatus::sink).setHeader("Receiver").setAutoWidth(true);
        sinks.addColumn(EventLog.SinkStatus::waiting).setHeader("Waiting").setAutoWidth(true);
        sinks.addColumn(s -> Format.at(s.oldestWaiting())).setHeader("Oldest waiting").setAutoWidth(true);
        sinks.addColumn(s -> s.failures() == 0 ? "" : s.failures() + " in a row: " + s.lastError()).setHeader("Failures").setAutoWidth(true);
        sinks.setAllRowsVisible(true);
        List<EventLog.SinkStatus> receivers = transactions.inTransaction(log::sinks);
        sinks.setItems(receivers);

        add(new H2("Events"), new Paragraph("Everything that happened, written together with the change itself. Click an event for its details."),
                filter, grid, older, new H3("Receivers"));
        add(receivers.isEmpty() ? new Paragraph("None. Set opengacha.events.webhooks or opengacha.events.log to send events somewhere.") : sinks);
        load(true);
    }

    private void load(boolean restart) {
        PlayerId of;
        try {
            of = player.isEmpty() ? null : new PlayerId(Long.parseLong(player.getValue().strip()));
        } catch (IllegalArgumentException e) {
            Actions.error("That is not a player ID");
            return;
        }
        if (restart) {
            shown.clear();
        }
        Long before = shown.isEmpty() ? null : shown.getLast().id();
        EventLog.Filter filter = new EventLog.Filter(of, text(type), text(actor), audit.getValue(), before);
        List<Event> page = transactions.inTransaction(dsl -> log.find(dsl, filter, PAGE));
        shown.addAll(page);
        List<Event> rows = List.copyOf(shown);
        grid.setItems(rows);
        grid.recalculateColumnWidths();
        older.setEnabled(page.size() == PAGE);
    }

    private static Pre details(Event event) {
        return new Pre(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(event.json()));
    }

    private static @Nullable String text(TextField field) {
        return field.getValue().isBlank() ? null : field.getValue().strip();
    }
}
