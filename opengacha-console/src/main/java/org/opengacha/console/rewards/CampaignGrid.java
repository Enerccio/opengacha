package org.opengacha.console.rewards;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.html.UnorderedList;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.data.renderer.ComponentRenderer;
import com.vaadin.flow.spring.security.AuthenticationContext;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.jooq.DSLContext;
import org.opengacha.config.CampaignDef;
import org.opengacha.config.CampaignDef.Kind;
import org.opengacha.console.Roles;
import org.opengacha.console.ui.Actions;
import org.opengacha.console.ui.Format;
import org.opengacha.console.ui.Prompt;
import org.opengacha.console.ui.StateBadge;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.rewards.Campaign;
import org.opengacha.rewards.Campaigns;

/** Campaigns of one kind with approve, reject, publish and cancel for admins; click one for its details. */
class CampaignGrid extends Grid<Campaign> {

    private final TransactionRunner transactions;
    private final Campaigns campaigns;
    private final AuthenticationContext authentication;
    private final Kind kind;
    private final BiConsumer<Campaign, HorizontalLayout> extraActions;

    /** @param progress how far a campaign is, such as its claims so far */
    CampaignGrid(TransactionRunner transactions, Campaigns campaigns, AuthenticationContext authentication, Kind kind,
            java.util.function.Function<Campaign, String> progress, BiConsumer<Campaign, HorizontalLayout> extraActions) {
        super(Campaign.class, false);
        this.transactions = transactions;
        this.campaigns = campaigns;
        this.authentication = authentication;
        this.kind = kind;
        this.extraActions = extraActions;
        addColumn(Campaign::id).setHeader("ID").setAutoWidth(true).setFlexGrow(0).setFrozen(true);
        addComponentColumn(c -> new StateBadge(c.state().name())).setHeader("State").setAutoWidth(true).setFlexGrow(0);
        addColumn(c -> rewards(c.definition())).setHeader("Gives").setAutoWidth(true);
        addColumn(progress::apply).setHeader("Used").setAutoWidth(true);
        addColumn(c -> Format.at(c.definition().until())).setHeader("Until").setAutoWidth(true);
        addColumn(c -> c.author() + (c.approver() == null ? "" : " / " + c.approver())).setHeader("Author / approver").setAutoWidth(true);
        if (authentication.hasRole(Roles.ADMIN)) {
            addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFrozenToEnd(true);
        }
        setItemDetailsRenderer(new ComponentRenderer<>(CampaignGrid::details));
        addThemeVariants(GridVariant.ROW_STRIPES);
        setAllRowsVisible(true);
        refresh();
    }

    void refresh() {
        List<Campaign> rows = transactions.inTransaction(dsl -> campaigns.all(dsl, kind));
        setItems(rows);
        recalculateColumnWidths();
    }

    static String rewards(CampaignDef def) {
        return String.join(", ", def.rewards().stream().map(Object::toString).toList());
    }

    private static UnorderedList details(Campaign campaign) {
        CampaignDef def = campaign.definition();
        CampaignDef.Eligibility who = def.eligibility();
        UnorderedList list = new UnorderedList();
        if (def.mail() != null) {
            list.add(new ListItem("\"" + def.mail().title() + "\": " + def.mail().body()));
        }
        if (def.promo() != null) {
            list.add(new ListItem((def.promo().shared() ? "One code for everyone: " + def.promo().code()
                    : "Up to " + def.promo().codes() + " single-use codes") + "; " + def.promo().perPlayer() + " per player"
                    + (def.promo().total() == null ? "" : ", " + def.promo().total() + " in all")));
        }
        list.add(new ListItem("From " + (def.from() == null ? "publishing" : Format.at(def.from())) + " until " + Format.at(def.until())));
        list.add(new ListItem("For " + (who.equals(CampaignDef.Eligibility.EVERYONE) ? "everyone" : String.join("; ", java.util.stream.Stream.of(
                who.regions().isEmpty() ? "" : "regions " + String.join(", ", who.regions()),
                who.registeredBefore() == null ? "" : "registered before " + Format.at(who.registeredBefore()),
                who.accountClasses().isEmpty() ? "" : "classes " + String.join(", ", who.accountClasses()),
                who.platforms().isEmpty() ? "" : "platforms " + String.join(", ", who.platforms()),
                who.players().isEmpty() ? "" : who.players().size() + " listed players").filter(s -> !s.isEmpty()).toList()))));
        list.add(new ListItem("Grant source " + def.source() + (def.reason() == null ? "" : "; " + def.reason())
                + (def.incidentRef() == null ? "" : " (" + def.incidentRef() + ")")));
        if (campaign.cancelledAt() != null) {
            list.add(new ListItem("Cancelled " + Format.at(campaign.cancelledAt()) + ": " + campaign.cancelReason()));
        }
        return list;
    }

    private HorizontalLayout actions(Campaign campaign) {
        String id = campaign.id();
        HorizontalLayout actions = new HorizontalLayout();
        switch (campaign.state()) {
            case DRAFT -> actions.add(new Button("Approve", click ->
                    act(dsl -> campaigns.approve(dsl, kind, id, Actions.actor(authentication)), "Approved " + id)));
            case APPROVED -> actions.add(
                    new Button("Reject", click -> act(dsl -> campaigns.reject(dsl, kind, id, Actions.actor(authentication)), "Back to draft: " + id)),
                    new Button("Publish", click -> act(dsl -> campaigns.publish(dsl, kind, id, Actions.actor(authentication)), "Published " + id)));
            case PUBLISHED -> {
                extraActions.accept(campaign, actions);
                actions.add(new Button("Cancel", click -> Prompt.ask("Cancel " + id, "Nobody can claim it any more, for good. "
                        + "What players already claimed stays theirs.", "Reason", true,
                        reason -> act(dsl -> campaigns.cancel(dsl, kind, id, Actions.actor(authentication), reason), "Cancelled " + id))));
            }
            case CANCELLED -> {
                // nothing left to do
            }
        }
        return actions;
    }

    private void act(Consumer<DSLContext> action, String success) {
        Actions.run(() -> transactions.inTransaction(dsl -> {
            action.accept(dsl);
            return null;
        }), success);
        refresh();
    }
}
