package org.opengacha.console.rewards;

import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.PermitAll;
import org.opengacha.config.CampaignDef.Kind;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.rewards.Campaigns;
import org.opengacha.rewards.Mailbox;

/** Mail campaigns: compensation, apologies and announcements for many players. */
@Route("mail")
@PageTitle("Mail campaigns")
@PermitAll
public class MailCampaignsView extends VerticalLayout {

    public MailCampaignsView(TransactionRunner transactions, Campaigns campaigns, Mailbox mailbox, AuthenticationContext authentication) {
        add(new H2("Mail campaigns"),
                new Paragraph("Import a file with mail_campaign sections to add some; it may hold nothing else. Mail to one player is sent from the player's page."),
                new CampaignGrid(transactions, campaigns, authentication, Kind.MAIL,
                        campaign -> transactions.inTransaction(dsl -> mailbox.claims(dsl, campaign.id())) + " claimed", (campaign, actions) -> {}));
    }
}
