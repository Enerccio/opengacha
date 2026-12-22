package org.opengacha.designer.ui;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.dom.Element;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** Small pieces the views share. */
final class Html {

    private Html() {}

    static Paragraph muted(String text) {
        Paragraph paragraph = new Paragraph(text);
        paragraph.addClassName("og-muted");
        return paragraph;
    }

    static Div card(Component... content) {
        Div card = new Div(content);
        card.addClassName("og-card");
        return card;
    }

    static Div fields(Component... content) {
        Div fields = new Div(content);
        fields.addClassName("og-fields");
        return fields;
    }

    static Span badge(String text, String style) {
        Span badge = new Span(text);
        badge.addClassNames("og-badge", style);
        return badge;
    }

    static Div tiles(Component... tiles) {
        Div row = new Div(tiles);
        row.addClassName("og-tiles");
        return row;
    }

    static Div tile(String label, String value) {
        Span number = new Span(value);
        number.getStyle().set("display", "block").set("font-size", "1.375rem").set("font-weight", "700");
        Div tile = new Div(muted(label), number);
        tile.addClassName("og-tile");
        return tile;
    }

    static Div table(List<String> header, List<List<String>> rows) {
        Element table = new Element("table");
        table.getClassList().add("og-table");
        table.appendChild(line("th", header));
        rows.forEach(row -> table.appendChild(line("td", row)));
        Div box = new Div();
        box.getStyle().set("overflow-x", "auto");
        box.getElement().appendChild(table);
        return box;
    }

    private static Element line(String cell, List<String> texts) {
        Element line = new Element("tr");
        texts.forEach(text -> line.appendChild(new Element(cell).setText(text)));
        return line;
    }

    static List<String> cells(String... cells) {
        return Arrays.asList(cells);
    }

    static String decimal(double value) {
        return String.format(Locale.ROOT, Math.abs(value) < 10 ? "%.2f" : Math.abs(value) < 1_000 ? "%.1f" : "%,.0f", value);
    }

    /** A value on one line, for lists. */
    static String summary(@Nullable Object value) {
        return switch (value) {
            case null -> "";
            case Map<?, ?> map -> map.entrySet().stream().map(entry -> entry.getKey() + ": " + nested(entry.getValue()))
                    .collect(Collectors.joining(", "));
            default -> nested(value);
        };
    }

    private static String nested(@Nullable Object value) {
        return switch (value) {
            case null -> "";
            case Map<?, ?> map -> "{" + summary(map) + "}";
            case List<?> list -> list.stream().map(Html::nested).collect(Collectors.joining(", ", "[", "]"));
            default -> value.toString();
        };
    }
}
