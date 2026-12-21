package org.opengacha.console.ui;

import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.UnorderedList;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.PermitAll;

@Route("")
@PageTitle("OpenGacha console")
@PermitAll
public class HomeView extends VerticalLayout {

    public HomeView() {
        add(new H2("Getting started"),
                new Paragraph("The catalog follows the four-eyes rule: whoever imports a version cannot approve it."),
                new UnorderedList(
                        new ListItem("Import: load the example bundle (or upload your YAML files) as one user."),
                        new ListItem("Rate tables, Banners, Shops: sign in as a second user to approve and publish."),
                        new ListItem("Players: look a player up, see wallet, items, pulls and purchases, and grant."),
                        new ListItem("Store (when enabled): play a player: buy premium, pull, buy from shops.")));
    }
}
