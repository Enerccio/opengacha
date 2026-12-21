package org.opengacha.console.ui;

import com.vaadin.flow.component.html.Span;

/** A lifecycle or schedule state as a coloured label. */
public class StateBadge extends Span {

    public StateBadge(String state) {
        super(state);
        addClassNames("og-state", "og-state-" + state);
    }
}
