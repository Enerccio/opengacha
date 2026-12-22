package org.opengacha.console.rewards;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.PermitAll;
import java.util.List;
import org.opengacha.config.CampaignDef;
import org.opengacha.config.CampaignDef.Kind;
import org.opengacha.console.ui.Actions;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.promo.PromoCodes;
import org.opengacha.rewards.Campaign;
import org.opengacha.rewards.Campaigns;

/** Promo campaigns, and generating their single-use codes. */
@Route("promo-codes")
@PageTitle("Promo codes")
@PermitAll
public class PromoCodesView extends VerticalLayout {

    private static final int MAX_SHOWN = 5_000;

    private final TransactionRunner transactions;
    private final PromoCodes promoCodes;
    private final AuthenticationContext authentication;
    private final CampaignGrid grid;

    public PromoCodesView(TransactionRunner transactions, Campaigns campaigns, PromoCodes promoCodes, AuthenticationContext authentication) {
        this.transactions = transactions;
        this.promoCodes = promoCodes;
        this.authentication = authentication;
        grid = new CampaignGrid(transactions, campaigns, authentication, Kind.PROMO_CODE, this::progress, this::extraActions);
        add(new H2("Promo codes"), new Paragraph("Import a file with promo_campaign sections to add some; it may hold nothing else."), grid);
    }

    private String progress(Campaign campaign) {
        CampaignDef.Promo promo = campaign.definition().promo();
        int redeemed = transactions.inTransaction(dsl -> promoCodes.redemptions(dsl, campaign.id()));
        if (promo.shared()) {
            return redeemed + (promo.total() == null ? "" : " of " + promo.total()) + " redeemed";
        }
        return redeemed + " redeemed, " + transactions.inTransaction(dsl -> promoCodes.generated(dsl, campaign.id())) + " of " + promo.codes() + " generated";
    }

    private void extraActions(Campaign campaign, HorizontalLayout actions) {
        if (!campaign.definition().promo().shared()) {
            actions.add(new Button("Generate codes", click -> ask(campaign)));
        }
    }

    private void ask(Campaign campaign) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Generate codes for " + campaign.id());
        IntegerField count = new IntegerField("How many");
        count.setMin(1);
        count.setMax(MAX_SHOWN);
        count.setValue(100);
        dialog.add(new Paragraph("The codes are shown once: only their hashes are stored."), count);
        Button generate = new Button("Generate", click -> {
            int wanted = count.getValue() == null ? 0 : count.getValue();
            if (wanted < 1 || wanted > MAX_SHOWN) {
                return; // the field shows its limits
            }
            List<String> codes = Actions.call(() -> transactions.inTransaction(dsl ->
                    promoCodes.generate(dsl, campaign.id(), wanted, Actions.actor(authentication))), "Generated " + wanted + " codes");
            if (codes != null) {
                dialog.close();
                show(campaign, codes);
                grid.refresh();
            }
        });
        generate.addThemeVariants(ButtonVariant.PRIMARY);
        dialog.getFooter().add(new Button("Cancel", click -> dialog.close()), generate);
        dialog.open();
    }

    private static void show(Campaign campaign, List<String> codes) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(codes.size() + " codes for " + campaign.id());
        dialog.setWidth("32rem");
        dialog.setCloseOnOutsideClick(false);
        TextArea text = new TextArea("Copy them now; they cannot be shown again");
        text.setValue(String.join("\n", codes));
        text.setReadOnly(true);
        text.setWidthFull();
        text.setMaxHeight("24rem");
        dialog.add(text);
        dialog.getFooter().add(new Button("I have copied them", click -> dialog.close()));
        dialog.open();
    }
}
