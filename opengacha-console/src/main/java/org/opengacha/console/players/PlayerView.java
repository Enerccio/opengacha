package org.opengacha.console.players;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.formlayout.FormLayout;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.radiobutton.RadioButtonGroup;
import com.vaadin.flow.component.tabs.TabSheet;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.PermitAll;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.account.Account;
import org.opengacha.account.AccountAdministration;
import org.opengacha.account.AccountChange;
import org.opengacha.account.AccountClass;
import org.opengacha.account.Accounts;
import org.opengacha.account.AgeStatus;
import org.opengacha.admin.AdminGrants;
import org.opengacha.admin.CatalogOverview;
import org.opengacha.admin.RoleLimits;
import org.opengacha.common.id.PlayerId;
import org.opengacha.console.Roles;
import org.opengacha.console.ui.Actions;
import org.opengacha.console.ui.Format;
import org.opengacha.engine.run.PityStates;
import org.opengacha.gacha.Gacha;
import org.opengacha.gacha.PullSummary;
import org.opengacha.inventory.Inventory;
import org.opengacha.inventory.OwnedItem;
import org.opengacha.payments.Payments;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.pricing.MoneyContext;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.pricing.PurchaseValues;
import org.opengacha.persistence.region.RegionStore;
import org.opengacha.rewards.GrantLine;
import org.opengacha.rewards.DropView;
import org.opengacha.rewards.Drops;
import org.opengacha.rewards.MailView;
import org.opengacha.rewards.Mailbox;
import org.opengacha.server.admin.AdminProperties;
import org.opengacha.server.admin.AdminRole;
import org.opengacha.shop.PurchaseSummary;
import org.opengacha.shop.Shops;
import org.opengacha.wallet.BalanceView;
import org.opengacha.wallet.LedgerEntry;
import org.opengacha.wallet.Wallet;

/** One player: account, wallet, ledger, items, pulls, purchases and pity, with grants and class changes. */
@Route("players/:id")
@PageTitle("Player")
@PermitAll
public class PlayerView extends VerticalLayout implements BeforeEnterObserver {

    private static final int HISTORY = 200;

    private final TransactionRunner transactions;
    private final Accounts accounts;
    private final AccountAdministration administration;
    private final Wallet wallet;
    private final Inventory inventory;
    private final Gacha gacha;
    private final Shops shops;
    private final Payments payments;
    private final PlayerPolicies policies;
    private final PurchaseValues values;
    private final AdminGrants grants;
    private final RoleLimits limits;
    private final Mailbox mailbox;
    private final Drops drops;
    private final CatalogOverview catalog;
    private final AuthenticationContext authentication;
    private final RegionStore regions;
    private PlayerId player;

    public PlayerView(TransactionRunner transactions, Accounts accounts, AccountAdministration administration, Wallet wallet,
            Inventory inventory, Gacha gacha, Shops shops, Payments payments, PlayerPolicies policies, PurchaseValues values, AdminGrants grants, AdminProperties admin,
            Mailbox mailbox, Drops drops, CatalogOverview catalog,
            AuthenticationContext authentication, RegionStore regions) {
        this.regions = regions;
        this.transactions = transactions;
        this.accounts = accounts;
        this.administration = administration;
        this.wallet = wallet;
        this.inventory = inventory;
        this.gacha = gacha;
        this.shops = shops;
        this.payments = payments;
        this.policies = policies;
        this.values = values;
        this.grants = grants;
        this.limits = admin.limits(Arrays.stream(AdminRole.values()).filter(role -> authentication.hasRole(role.name()))
                .collect(Collectors.toSet())); // the same as in the API
        this.mailbox = mailbox;
        this.drops = drops;
        this.catalog = catalog;
        this.authentication = authentication;
    }

    @Override
    public void beforeEnter(BeforeEnterEvent event) {
        try {
            player = new PlayerId(Long.parseLong(event.getRouteParameters().get("id").orElseThrow()));
        } catch (RuntimeException e) {
            event.forwardTo(PlayersView.class);
            return;
        }
        render();
    }

    private void render() {
        removeAll();
        var account = transactions.inTransaction(dsl -> accounts.find(dsl, player));
        if (account.isEmpty()) {
            add(new H2("No player " + player));
            return;
        }
        var a = account.get();
        add(new H2(Format.orEmpty(a.displayName()).isEmpty() ? "Player " + player.value() : a.displayName() + " (" + player.value() + ")"),
                new Paragraph("Region " + regionCode(a.region()) + " · class " + a.accountClass() + " · age " + a.ageStatus()
                        + (a.jurisdiction() == null ? "" : " · " + a.jurisdiction()) + " · created " + Format.at(a.createdAt())
                        + (a.disabled() ? " · DISABLED since " + Format.at(a.disabledAt()) : "")
                        + (a.flaggedAt() == null ? "" : " · flagged for review " + Format.at(a.flaggedAt()))));

        TabSheet tabs = new TabSheet();
        tabs.setWidthFull();
        tabs.add("Wallet", balances());
        tabs.add("Ledger", ledger());
        tabs.add("Items", items());
        tabs.add("Pulls", pulls());
        tabs.add("Purchases", purchases());
        tabs.add("Store purchases", storePurchases());
        tabs.add("Mail", mail());
        tabs.add("Drops", drops());
        tabs.add("Pity", pity());
        tabs.add("Account log", accountLog());
        tabs.add("Jurisdiction", jurisdiction(a));
        if (Roles.support(authentication)) {
            tabs.add("Grant", grantForm());
            tabs.add("Account class", classForm(a.accountClass()));
            tabs.add("Account status", statusForm(a.disabled(), a.flaggedAt() != null));
        }
        add(tabs);
    }

    private Component balances() {
        List<BalanceView> rows = transactions.inTransaction(dsl -> wallet.balances(dsl, player, Duration.ofDays(7)));
        Grid<BalanceView> grid = new Grid<>(BalanceView.class, false);
        grid.addColumn(b -> b.currency().value()).setHeader("Currency");
        grid.addColumn(b -> b.amount().value()).setHeader("Balance");
        grid.addColumn(b -> b.paid().value()).setHeader("Paid");
        grid.addColumn(b -> b.free().value()).setHeader("Free");
        grid.addColumn(b -> b.debt().value() == 0 ? "" : "-" + b.debt().value()).setHeader("Debt");
        grid.addColumn(b -> b.expiringSoon().value()).setHeader("Expiring in 7 days");
        grid.addColumn(b -> Format.at(b.nextExpiry())).setHeader("Next expiry");
        grid.setItems(rows);
        grid.setAllRowsVisible(true);
        return grid;
    }

    private Component ledger() {
        List<LedgerEntry> rows = transactions.inTransaction(dsl -> wallet.history(dsl, player, HISTORY));
        Grid<LedgerEntry> grid = new Grid<>(LedgerEntry.class, false);
        grid.addColumn(e -> Format.at(e.createdAt())).setHeader("At").setAutoWidth(true);
        grid.addColumn(e -> e.currency().value()).setHeader("Currency").setAutoWidth(true);
        grid.addColumn(LedgerEntry::delta).setHeader("Change").setAutoWidth(true);
        grid.addColumn(LedgerEntry::balanceAfter).setHeader("Balance").setAutoWidth(true);
        grid.addColumn(e -> e.reason().name()).setHeader("Reason").setAutoWidth(true);
        grid.addColumn(e -> e.sourceType().name() + " " + e.sourceRef().value()).setHeader("Source").setAutoWidth(true);
        grid.setItems(rows);
        grid.setHeight("28rem");
        return grid;
    }

    private Component items() {
        List<OwnedItem> rows = transactions.inTransaction(dsl -> inventory.items(dsl, player));
        Grid<OwnedItem> grid = new Grid<>(OwnedItem.class, false);
        grid.addColumn(i -> i.item().value()).setHeader("Item").setAutoWidth(true);
        grid.addColumn(OwnedItem::category).setHeader("Category").setAutoWidth(true);
        grid.addColumn(OwnedItem::rarity).setHeader("Rarity").setAutoWidth(true);
        grid.addColumn(OwnedItem::copies).setHeader("Copies").setAutoWidth(true);
        grid.addColumn(i -> Format.at(i.firstAcquiredAt())).setHeader("First acquired").setAutoWidth(true);
        grid.setItems(rows);
        grid.setHeight("28rem");
        return grid;
    }

    private Component pulls() {
        List<PullSummary> rows = transactions.inTransaction(dsl -> gacha.history(dsl, player, HISTORY));
        Grid<PullSummary> grid = new Grid<>(PullSummary.class, false);
        grid.addColumn(p -> Format.at(p.at())).setHeader("At").setAutoWidth(true);
        grid.addColumn(p -> p.banner().value()).setHeader("Banner").setAutoWidth(true);
        grid.addColumn(p -> p.kind().name()).setHeader("Roll").setAutoWidth(true);
        grid.addColumn(p -> p.item().value()).setHeader("Item").setAutoWidth(true);
        grid.addColumn(PullSummary::rarity).setHeader("Rarity").setAutoWidth(true);
        grid.addColumn(p -> p.featured() ? "featured" : "").setHeader("Featured").setAutoWidth(true);
        grid.addColumn(p -> p.pityTriggered().name()).setHeader("Pity").setAutoWidth(true);
        grid.addColumn(p -> Format.orEmpty(p.outcome())).setHeader("Outcome").setAutoWidth(true);
        grid.setItems(rows);
        grid.setHeight("28rem");
        return grid;
    }

    private Component purchases() {
        List<PurchaseSummary> rows = transactions.inTransaction(dsl -> shops.history(dsl, player, HISTORY));
        Grid<PurchaseSummary> grid = new Grid<>(PurchaseSummary.class, false);
        grid.addColumn(p -> Format.at(p.at())).setHeader("At").setAutoWidth(true);
        grid.addColumn(p -> p.shopId() + " v" + p.version()).setHeader("Shop").setAutoWidth(true);
        grid.addColumn(PurchaseSummary::offerId).setHeader("Offer").setAutoWidth(true);
        grid.addColumn(p -> p.amount() + " " + (p.item() != null ? p.item() : p.currency())).setHeader("Got").setAutoWidth(true);
        grid.addColumn(p -> p.priceAmount() + " " + p.priceCurrency()).setHeader("Paid").setAutoWidth(true);
        grid.setItems(rows);
        grid.setHeight("28rem");
        return grid;
    }

    private Component mail() {
        List<MailView> rows = transactions.inTransaction(dsl -> mailbox.inbox(dsl, player));
        Grid<MailView> grid = new Grid<>(MailView.class, false);
        grid.addColumn(m -> Format.at(m.sentAt())).setHeader("Sent").setAutoWidth(true);
        grid.addColumn(MailView::title).setHeader("Title").setAutoWidth(true);
        grid.addColumn(m -> Format.rewards(m.attachments())).setHeader("Attached").setAutoWidth(true);
        grid.addColumn(m -> Format.at(m.expiresAt())).setHeader("Expires").setAutoWidth(true);
        grid.addColumn(m -> Format.at(m.claimedAt())).setHeader("Claimed").setAutoWidth(true);
        grid.setItems(rows);
        grid.setHeight("20rem");
        VerticalLayout layout = new VerticalLayout(grid);
        layout.setPadding(false);
        if (Roles.support(authentication)) {
            layout.add(mailForm());
        }
        return layout;
    }

    /** Mail to this player, from the grant source {@code mail}, whose policy limits what may be attached. */
    private Component mailForm() {
        TextField title = new TextField("Title");
        TextField body = new TextField("Text");
        body.setWidth("20rem");
        ComboBox<String> currency = new ComboBox<>("Attach currency");
        currency.setItems(transactions.inTransaction(catalog::currencies).keySet());
        currency.setClearButtonVisible(true);
        com.vaadin.flow.component.textfield.IntegerField amount = new com.vaadin.flow.component.textfield.IntegerField("Amount");
        amount.setMin(1);
        TextField reason = new TextField("Reason");
        String ref = "console:" + UUID.randomUUID(); // one form, one mail, however often it is clicked
        java.util.function.Supplier<AdminGrants.@Nullable Request> request = () -> {
            if (currency.getValue() != null && (amount.getValue() == null || amount.getValue() < 1)) {
                Actions.error("Say how much " + currency.getValue() + " to attach");
                return null;
            }
            List<GrantLine> lines = currency.getValue() == null ? List.of()
                    : List.of(GrantLine.currency(currency.getValue(), amount.getValue()));
            return new AdminGrants.Request(lines, blankToNull(reason.getValue()), null);
        };
        Button send = new Button("Send mail", click -> {
            AdminGrants.Request what = request.get();
            if (what != null) {
                change(tx -> grants.mail(tx, ref, what, new AdminGrants.Text(title.getValue(), body.getValue(), null),
                        Actions.actor(authentication), limits) != null);
            }
        });
        Button propose = new Button("Propose", click -> {
            AdminGrants.Request what = request.get();
            if (what != null) {
                propose(what, new AdminGrants.Text(title.getValue(), body.getValue(), null));
            }
        });
        HorizontalLayout form = new HorizontalLayout(title, body, currency, amount, reason, send, propose);
        form.setAlignItems(com.vaadin.flow.component.orderedlayout.FlexComponent.Alignment.BASELINE);
        form.setWrap(true);
        return form;
    }

    private Component drops() {
        List<DropView> rows = transactions.inTransaction(dsl -> drops.history(dsl, player, HISTORY));
        Grid<DropView> grid = new Grid<>(DropView.class, false);
        grid.addColumn(d -> Format.at(d.openedAt())).setHeader("Opened").setAutoWidth(true);
        grid.addColumn(DropView::type).setHeader("Type").setAutoWidth(true);
        grid.addColumn(d -> Format.rewards(d.contents())).setHeader("Contents").setAutoWidth(true);
        grid.addColumn(d -> d.state().name()).setHeader("State").setAutoWidth(true);
        grid.addColumn(d -> d.onAbandon().name()).setHeader("If left behind").setAutoWidth(true);
        grid.addColumn(d -> Format.at(d.closedAt())).setHeader("Closed").setAutoWidth(true);
        grid.setItems(rows);
        grid.setHeight("28rem");
        return grid;
    }

    private Component storePurchases() {
        List<org.opengacha.payments.PurchaseSummary> rows = transactions.inTransaction(dsl -> payments.history(dsl, player, HISTORY));
        Grid<org.opengacha.payments.PurchaseSummary> grid = new Grid<>(org.opengacha.payments.PurchaseSummary.class, false);
        grid.addColumn(p -> Format.at(p.creditedAt())).setHeader("At").setAutoWidth(true);
        grid.addColumn(p -> p.platform().name() + (p.sandbox() ? " (test)" : "")).setHeader("Store").setAutoWidth(true);
        grid.addColumn(p -> p.productId() + (p.quantity() == 1 ? "" : " ×" + p.quantity())).setHeader("Product").setAutoWidth(true);
        var worth = transactions.inTransaction(dsl -> values.values(dsl, player));
        grid.addColumn(p -> {
            PurchaseValues.Value value = worth.get(p.purchaseId());
            return value == null ? "" : Format.money(value.total()) + (value.derived() ? " (from the price catalog)" : "");
        }).setHeader("Price").setAutoWidth(true);
        grid.addColumn(p -> p.storeTransactionId()).setHeader("Transaction").setAutoWidth(true);
        grid.addColumn(p -> Format.at(p.refundedAt())).setHeader("Refunded").setAutoWidth(true);
        grid.setItems(rows);
        grid.setHeight("28rem");
        VerticalLayout layout = new VerticalLayout(grid);
        transactions.inTransaction(dsl -> values.averages(dsl, player)).forEach(average -> layout.add(new Paragraph(
                "Paid on average " + average.perUnit().toPlainString() + " " + average.moneyCurrency() + " minor units per " + average.currency()
                        + ", over " + average.units() + " units" + (average.derived() ? " (some prices from the price catalog)" : ""))));
        layout.setPadding(false);
        return layout;
    }

    /** What applies to the player, and the attributes it depends on. */
    private Component jurisdiction(Account account) {
        VerticalLayout layout = new VerticalLayout(Format.terms(transactions.inTransaction(dsl ->
                policies.terms(dsl, player, MoneyContext.UNKNOWN))));
        if (Roles.support(authentication)) {
            TextField country = new TextField("Jurisdiction (ISO country)");
            country.setValue(Format.orEmpty(account.jurisdiction()));
            ComboBox<AgeStatus> age = new ComboBox<>("Age", AgeStatus.values());
            age.setValue(account.ageStatus());
            Checkbox consent = new Checkbox("Guardian consent", account.guardianConsent());
            TextField reason = new TextField("Reason");
            Button save = new Button("Change", click -> change(tx -> {
                administration.setJurisdiction(tx, blankToNull(country.getValue()), Actions.actor(authentication), reason.getValue());
                administration.setAgeStatus(tx, age.getValue(), consent.getValue(), Actions.actor(authentication), reason.getValue());
                return true;
            }));
            HorizontalLayout form = new HorizontalLayout(country, age, consent, reason, save);
            form.setAlignItems(com.vaadin.flow.component.orderedlayout.FlexComponent.Alignment.BASELINE);
            layout.add(form);
        }
        return layout;
    }

    private Component pity() {
        PityStates states = transactions.inTransaction(dsl -> gacha.pity(dsl, player));
        VerticalLayout layout = new VerticalLayout();
        if (states.pools().isEmpty()) {
            layout.add(new Paragraph("No pity counters yet."));
        }
        Map<String, String> pools = new TreeMap<>();
        states.pools().forEach((pool, state) -> {
            Map<String, Integer> counters = new TreeMap<>();
            state.values().forEach((key, value) -> counters.put(key.value(), value));
            pools.put(pool.value(), counters.toString());
        });
        pools.forEach((pool, counters) -> layout.add(new Paragraph(pool + ": " + counters)));
        return layout;
    }

    private Component accountLog() {
        List<AccountChange> rows = transactions.inTransaction(dsl -> administration.history(dsl, player));
        Grid<AccountChange> grid = new Grid<>(AccountChange.class, false);
        grid.addColumn(c -> c.toString()).setHeader("Change");
        grid.setItems(rows);
        grid.setAllRowsVisible(true);
        return grid;
    }

    /** A grant through the single audited grant path, as source admin_grant. */
    private Component grantForm() {
        Map<String, String> currencies = transactions.inTransaction(catalog::currencies);
        List<String> items = transactions.inTransaction(catalog::items);
        RadioButtonGroup<String> kind = new RadioButtonGroup<>("Grant");
        kind.setItems("Currency", "Item");
        kind.setValue("Currency");
        ComboBox<String> currency = new ComboBox<>("Currency", currencies.keySet());
        ComboBox<String> item = new ComboBox<>("Item", items);
        item.setVisible(false);
        kind.addValueChangeListener(change -> {
            currency.setVisible(change.getValue().equals("Currency"));
            item.setVisible(change.getValue().equals("Item"));
        });
        IntegerField amount = new IntegerField("Amount or copies");
        amount.setMin(1);
        amount.setValue(1);
        TextField reason = new TextField("Reason");
        TextField ticket = new TextField("Ticket");
        String ref = "console:" + UUID.randomUUID(); // one form, one grant, however often it is clicked
        java.util.function.Supplier<AdminGrants.@Nullable Request> request = () -> {
            boolean ofCurrency = kind.getValue().equals("Currency");
            if (amount.getValue() == null || amount.getValue() < 1 || (ofCurrency ? currency : item).getValue() == null) {
                Actions.error("Choose what to grant, and how much");
                return null;
            }
            return new AdminGrants.Request(List.of(ofCurrency ? GrantLine.currency(currency.getValue(), amount.getValue())
                    : GrantLine.item(item.getValue(), amount.getValue())), blankToNull(reason.getValue()), blankToNull(ticket.getValue()));
        };
        Button grant = new Button("Grant", click -> {
            AdminGrants.Request what = request.get();
            if (what != null && Actions.run(() -> transactions.inPlayerTransaction(player, tx ->
                    grants.grant(tx, ref, what, Actions.actor(authentication), limits)), "Granted")) {
                render();
            }
        });
        Button propose = new Button("Propose", click -> {
            AdminGrants.Request what = request.get();
            if (what != null) {
                propose(what, null);
            }
        });
        grant.addThemeVariants(ButtonVariant.PRIMARY);
        FormLayout form = new FormLayout(kind, currency, item, amount, reason, ticket);
        VerticalLayout layout = new VerticalLayout(new Paragraph("Grants use the admin_grant source and its policy: what it may "
                + "grant, its limits, required fields and the approval threshold. For more than you may give alone, propose it; a second admin "
                + "decides under Approvals."), form, new HorizontalLayout(grant, propose));
        return layout;
    }

    /** Asks a second admin; nothing is given until they approve. */
    private void propose(AdminGrants.Request request, AdminGrants.@Nullable Text mail) {
        if (Actions.run(() -> transactions.inPlayerTransaction(player, tx -> grants.propose(tx, request, mail, Actions.actor(authentication))),
                "Proposed. A second admin finds it under Approvals")) {
            render();
        }
    }

    private Component classForm(AccountClass current) {
        ComboBox<AccountClass> accountClass = new ComboBox<>("Account class", AccountClass.values());
        accountClass.setValue(current);
        TextField reason = new TextField("Reason");
        Button change = new Button("Change", click -> {
            if (Actions.run(() -> transactions.inPlayerTransaction(player, tx -> {
                administration.changeClass(tx, accountClass.getValue(), Actions.actor(authentication), reason.getValue());
                return null;
            }), "Changed")) {
                render();
            }
        });
        return new VerticalLayout(new HorizontalLayout(accountClass, reason), change);
    }

    private Component statusForm(boolean disabled, boolean flagged) {
        TextField reason = new TextField("Reason");
        Button toggle = new Button(disabled ? "Enable account" : "Disable account", click -> change(tx -> disabled
                ? administration.enable(tx, Actions.actor(authentication), reason.getValue())
                : administration.disable(tx, Actions.actor(authentication), reason.getValue())));
        Button flag = new Button(flagged ? "Clear review flag" : "Flag for review", click -> change(tx -> flagged
                ? administration.clearFlag(tx, Actions.actor(authentication), reason.getValue())
                : administration.flag(tx, Actions.actor(authentication), reason.getValue())));
        return new VerticalLayout(new Paragraph("A disabled account cannot log in or play. A flag only marks the account "
                + "for review; the player does not see it."), reason, new HorizontalLayout(toggle, flag));
    }

    private void change(org.opengacha.persistence.PlayerWork<Boolean> work) {
        if (Actions.run(() -> transactions.inPlayerTransaction(player, work), "Changed")) {
            render();
        }
    }

    private String regionCode(org.opengacha.common.id.RegionId region) {
        return transactions.inTransaction(regions::findAll).stream().filter(r -> r.id().equals(region))
                .map(r -> r.code()).findFirst().orElse(region.toString());
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }
}
