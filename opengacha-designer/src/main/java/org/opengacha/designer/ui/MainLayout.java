package org.opengacha.designer.ui;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.applayout.AppLayout;
import com.vaadin.flow.component.applayout.DrawerToggle;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.sidenav.SideNav;
import com.vaadin.flow.component.sidenav.SideNavItem;
import com.vaadin.flow.router.Layout;
import java.util.List;
import org.opengacha.designer.workspace.Snapshot;
import org.opengacha.designer.workspace.Workspace;

/** The frame of every page: what there is to edit, unsaved edits, undo and save. */
@Layout
public class MainLayout extends AppLayout {

    private final Workspace workspace;
    private final Span state = new Span();
    private final Button problems = new Button("", click -> UI.getCurrent().navigate(""));
    private final Button undo;
    private final Button redo;
    private final Button save;

    public MainLayout(EditSession session) {
        this.workspace = session.workspace();
        Span title = new Span("OpenGacha designer");
        title.getStyle().set("font-weight", "700");
        undo = new Button(VaadinIcon.ARROW_BACKWARD.create(), click -> step(workspace::undo));
        undo.setAriaLabel("Undo");
        undo.setTooltipText("Undo");
        redo = new Button(VaadinIcon.ARROW_FORWARD.create(), click -> step(workspace::redo));
        redo.setAriaLabel("Redo");
        redo.setTooltipText("Redo");
        save = new Button("Save", click -> {
            if (EditSession.attempt(() -> EditSession.info("Saved " + String.join(", ", workspace.save())))) {
                EditSession.refresh();
            }
        });
        save.addThemeVariants(ButtonVariant.PRIMARY);
        problems.addThemeVariants(ButtonVariant.TERTIARY);
        HorizontalLayout header = new HorizontalLayout(new DrawerToggle(), title, problems, state, undo, redo, save);
        header.setWidthFull();
        header.setAlignItems(FlexComponent.Alignment.CENTER);
        header.expand(title);
        header.getStyle().set("padding", "0 1rem");
        addToNavbar(header);

        SideNav bundle = new SideNav("Bundle");
        bundle.addItem(new SideNavItem("Files and problems", "", VaadinIcon.FILE_TEXT.create()),
                new SideNavItem("Compare rate tables", "compare", VaadinIcon.SPLIT_H.create()));
        SideNav gacha = nav("Gacha", List.of("rate_table", "banner", "banner_types", "pity_pools"));
        SideNav content = nav("Items", List.of("items", "categories", "pools", "acquisition_rules"));
        SideNav economy = nav("Economy", List.of("currencies", "reward_rules", "shop", "store_products", "price_catalog"));
        SideNav rest = nav("Rules and campaigns", List.of("grant_sources", "jurisdiction_policies", "drop_types", "mail_campaign", "promo_campaign"));
        addToDrawer(bundle, gacha, content, economy, rest);
        session.layout(this::update);
        update();
    }

    private static SideNav nav(String label, List<String> sections) {
        SideNav nav = new SideNav(label);
        sections.forEach(section -> nav.addItem(new SideNavItem(Links.title(section), "section/" + section)));
        return nav;
    }

    private static void step(Runnable step) {
        step.run();
        EditSession.refresh();
    }

    private void update() {
        Snapshot snapshot = workspace.current().orElse(null);
        undo.setEnabled(workspace.canUndo());
        redo.setEnabled(workspace.canRedo());
        int changed = snapshot == null ? 0 : snapshot.changedFiles().size();
        save.setEnabled(changed > 0);
        state.setText(snapshot == null ? "" : changed == 0 ? "All saved" : changed == 1 ? "1 unsaved file" : changed + " unsaved files");
        state.setClassName("og-muted");
        int count = snapshot == null ? 0 : snapshot.problems().size();
        problems.setText(snapshot == null ? "" : count == 0 ? "No problems" : count == 1 ? "1 problem" : count + " problems");
        problems.setVisible(snapshot != null);
        problems.setClassName("og-good", count == 0);
        problems.setClassName("og-bad", count > 0);
    }
}
