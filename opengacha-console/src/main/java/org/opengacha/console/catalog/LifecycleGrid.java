package org.opengacha.console.catalog;

import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import org.opengacha.admin.VersionSummary;
import org.opengacha.console.ui.Format;
import org.opengacha.console.ui.StateBadge;

/** A grid of catalog versions with their lifecycle: who authored, approved and published each. */
public class LifecycleGrid extends Grid<VersionSummary> {

    public LifecycleGrid(boolean versioned) {
        super(VersionSummary.class, false);
        addColumn(VersionSummary::id).setHeader("ID").setAutoWidth(true).setFlexGrow(0).setFrozen(true);
        if (versioned) {
            addColumn(VersionSummary::version).setHeader("Version").setAutoWidth(true).setFlexGrow(0);
        }
        addComponentColumn(v -> new StateBadge(v.state())).setHeader("State").setAutoWidth(true).setFlexGrow(0);
        addColumn(VersionSummary::detail).setHeader("Detail").setAutoWidth(true);
        addColumn(v -> v.authoredBy() + " · " + Format.at(v.authoredAt())).setHeader("Imported").setAutoWidth(true);
        addColumn(v -> v.approvedBy() == null ? "" : v.approvedBy() + " · " + Format.at(v.approvedAt()))
                .setHeader("Approved").setAutoWidth(true);
        addColumn(v -> v.publishedBy() == null ? "" : v.publishedBy() + " · " + Format.at(v.publishedAt()))
                .setHeader("Published").setAutoWidth(true);
        addThemeVariants(GridVariant.ROW_STRIPES);
        setAllRowsVisible(true);
    }
}
