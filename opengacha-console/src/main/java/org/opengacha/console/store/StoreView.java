package org.opengacha.console.store;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.markdown.Markdown;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.tabs.TabSheet;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.NotFoundException;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.RolesAllowed;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.opengacha.gacha.BannerTarget;
import org.opengacha.account.Account;
import org.opengacha.account.Accounts;
import org.opengacha.account.DevIdentityVerifier;
import org.opengacha.account.LoginIdentity;
import org.opengacha.admin.PlayerDirectory;
import org.opengacha.admin.PlayerSummary;
import org.opengacha.catalog.BannerView;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.PullPricing;
import org.opengacha.common.id.ItemId;
import org.opengacha.config.ShopDef;
import org.opengacha.console.ConsoleProperties;
import org.opengacha.console.Roles;
import org.opengacha.console.ui.Actions;
import org.opengacha.console.ui.Format;
import org.opengacha.engine.PityState;
import org.opengacha.gacha.Gacha;
import org.opengacha.gacha.PullBatch;
import org.opengacha.gacha.PullResult;
import org.opengacha.gacha.RewardGrant;
import org.opengacha.inventory.Inventory;
import org.opengacha.inventory.OwnedItem;
import org.opengacha.payments.DebtStatus;
import org.opengacha.payments.Payments;
import org.opengacha.payments.ProductView;
import org.opengacha.payments.PurchaseSummary;
import org.opengacha.payments.Refunds;
import org.opengacha.payments.store.StoreNotification;
import org.opengacha.payments.store.VerifiedPurchase;
import org.opengacha.config.StoreProductsDef.Store;
import org.opengacha.config.DropTypesDef;
import org.opengacha.admin.CatalogOverview;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.SourceRef;
import org.opengacha.persistence.PlayerWork;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.promo.PromoCodes;
import org.opengacha.rewards.DropView;
import org.opengacha.rewards.Drops;
import org.opengacha.rewards.MailView;
import org.opengacha.rewards.Mailbox;
import org.opengacha.pricing.MoneyContext;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.pricing.PlayerTerms;
import org.opengacha.persistence.region.Region;
import org.opengacha.persistence.region.RegionStore;
import org.opengacha.shop.OfferView;
import org.opengacha.shop.Purchase;
import org.opengacha.shop.Shops;
import org.opengacha.wallet.BalanceView;
import org.opengacha.wallet.Platform;
import org.opengacha.wallet.Wallet;

/**
 * The demo store: the player side of the backend, played as any player. Everything goes through
 * the same services as the player API: pulls, shop purchases, the wallet. Premium currency comes
 * from simulated store purchases, credited and refunded as real ones are, but marked as tests.
 */
@Route("store")
@PageTitle("Demo store")
@RolesAllowed(Roles.ADMIN)
public class StoreView extends VerticalLayout implements BeforeEnterObserver {

    private final TransactionRunner transactions;
    private final ConsoleProperties properties;
    private final PlayerDirectory directory;
    private final RegionStore regions;
    private final Accounts accounts;
    private final Banners banners;
    private final Gacha gacha;
    private final Shops shops;
    private final Payments payments;
    private final Refunds refunds;
    private final PlayerPolicies policies;
    private final Mailbox mailbox;
    private final PromoCodes promoCodes;
    private final Drops drops;
    private final CatalogDocuments documents;
    private final CatalogOverview catalog;
    private final Wallet wallet;
    private final Inventory inventory;
    private final Clock clock;
    private final ComboBox<PlayerSummary> playerPicker = new ComboBox<>("Play as");
    private final Div content = new Div();
    private PlayerSummary player;
    private int selectedTab;

    public StoreView(TransactionRunner transactions, ConsoleProperties properties, PlayerDirectory directory,
            RegionStore regions, Accounts accounts, Banners banners, Gacha gacha, Shops shops, Payments payments, Refunds refunds,
            PlayerPolicies policies, Mailbox mailbox, PromoCodes promoCodes, Drops drops, CatalogDocuments documents,
            CatalogOverview catalog, Wallet wallet, Inventory inventory, Clock clock) {
        this.transactions = transactions;
        this.properties = properties;
        this.directory = directory;
        this.regions = regions;
        this.accounts = accounts;
        this.banners = banners;
        this.gacha = gacha;
        this.shops = shops;
        this.payments = payments;
        this.refunds = refunds;
        this.policies = policies;
        this.mailbox = mailbox;
        this.promoCodes = promoCodes;
        this.drops = drops;
        this.documents = documents;
        this.catalog = catalog;
        this.wallet = wallet;
        this.inventory = inventory;
        this.clock = clock;

        playerPicker.setItemLabelGenerator(p -> (p.displayName() == null ? "player" : p.displayName()) + " · " + p.region()
                + " · " + p.id().value());
        playerPicker.setWidth("28rem");
        playerPicker.addValueChangeListener(change -> {
            player = change.getValue();
            render();
        });
        Button create = new Button("New demo player", click -> newPlayer());
        HorizontalLayout top = new HorizontalLayout(playerPicker, create);
        top.setAlignItems(FlexComponent.Alignment.BASELINE);
        content.setWidthFull();
        add(new H2("Demo store"), top, content);
        loadPlayers();
    }

    @Override
    public void beforeEnter(BeforeEnterEvent event) {
        if (!properties.demoStoreEnabled()) {
            event.rerouteToError(NotFoundException.class);
        }
    }

    private void loadPlayers() {
        List<PlayerSummary> players = transactions.inTransaction(dsl -> directory.newest(dsl, 200));
        playerPicker.setItems(players);
    }

    private void newPlayer() {
        List<Region> all = transactions.inTransaction(regions::findAll);
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("New demo player");
        ComboBox<Region> region = new ComboBox<>("Region", all);
        region.setItemLabelGenerator(r -> r.code() + " (" + r.timezone() + ")");
        if (!all.isEmpty()) {
            region.setValue(all.getFirst());
        }
        TextField name = new TextField("Display name");
        name.setValue("Demo " + (System.currentTimeMillis() % 10_000));
        Button create = new Button("Create", click -> {
            Account account = Actions.call(() -> transactions.inTransaction(dsl -> accounts.create(dsl, region.getValue().id(),
                    new LoginIdentity(DevIdentityVerifier.PROVIDER, "demo-" + UUID.randomUUID()), name.getValue(), null)),
                    "Created");
            if (account != null) {
                dialog.close();
                loadPlayers();
                transactions.inTransaction(dsl -> directory.newest(dsl, 200)).stream()
                        .filter(p -> p.id().equals(account.id())).findFirst().ifPresent(playerPicker::setValue);
            }
        });
        create.addThemeVariants(ButtonVariant.PRIMARY);
        dialog.add(new VerticalLayout(region, name));
        dialog.getFooter().add(new Button("Cancel", click -> dialog.close()), create);
        dialog.open();
    }

    private void render() {
        content.removeAll();
        if (player == null) {
            content.add(new Paragraph("Pick a player or create one. New players start with nothing: buy premium currency first."));
            return;
        }
        content.add(walletStrip());
        TabSheet tabs = new TabSheet();
        tabs.setWidthFull();
        tabs.add("Banners", bannerCards());
        tabs.add("Shops", shopOffers());
        tabs.add("Mail and codes", mail());
        tabs.add("Chests", chests());
        tabs.add("Collection", collection());
        tabs.setSelectedIndex(selectedTab); // an action renders everything again
        tabs.addSelectedChangeListener(change -> selectedTab = tabs.getSelectedIndex());
        content.add(tabs);
    }

    // ---------------------------------------------------------------- wallet

    private Component walletStrip() {
        List<BalanceView> balances = transactions.inTransaction(dsl -> wallet.balances(dsl, player.id(), Duration.ofDays(7)));
        Div cards = new Div();
        cards.addClassName("og-cards");
        for (BalanceView balance : balances) {
            Div card = new Div();
            card.addClassName("og-card");
            Span amount = new Span(String.valueOf(balance.amount().value()));
            amount.addClassName("og-big");
            Span detail = new Span(balance.currency().value() + (balance.paid().value() > 0 ? " · paid " + balance.paid().value()
                    + ", free " + balance.free().value() : "")
                    + (balance.debt().value() > 0 ? " · owes " + balance.debt().value() : ""));
            detail.addClassName("og-muted");
            card.add(amount, new Div(detail));
            cards.add(card);
        }
        if (balances.isEmpty()) {
            cards.add(new Span("Empty wallet."));
        }
        HorizontalLayout buy = new HorizontalLayout();
        buy.setAlignItems(FlexComponent.Alignment.BASELINE);
        buy.add(new Span("Simulated purchase:"));
        List<ProductView> products = transactions.inTransaction(dsl -> payments.products(dsl, Platform.WEB));
        for (ProductView product : products) {
            buy.add(new Button(product.productId(), click -> {
                VerifiedPurchase purchase = new VerifiedPurchase("demo-" + UUID.randomUUID(), product.storeProductId(), 1,
                        clock.instant(), null, player.id(), true);
                if (Actions.run(() -> transactions.inPlayerTransaction(player.id(), tx -> payments.credit(tx, Platform.WEB, purchase)), null)) {
                    render();
                }
            }));
        }
        if (products.isEmpty()) {
            buy.add(new Span("no web store products in the catalog"));
        } else {
            buy.add(new Button("Refund the last purchase", click -> refundLast()));
        }
        DebtStatus debt = transactions.inTransaction(dsl -> refunds.status(dsl, player.id()));
        if (!debt.debts().isEmpty()) {
            buy.add(new Span("In debt after a refund"
                    + (debt.graceEndsAt() == null ? "" : "; cover it before " + Format.at(debt.graceEndsAt()))));
        }
        buy.getStyle().set("flex-wrap", "wrap");
        return new VerticalLayout(cards, buy);
    }

    private PlayerTerms terms() {
        return transactions.inTransaction(dsl -> policies.terms(dsl, player.id(), new MoneyContext(Store.WEB, null)));
    }

    /** What the store would do: report a refund, which is then processed as the clawback policy says. */
    private void refundLast() {
        PurchaseSummary last = transactions.inTransaction(dsl -> payments.history(dsl, player.id(), 100)).stream()
                .filter(p -> p.sandbox() && p.refundedAt() == null).findFirst().orElse(null);
        if (last == null) {
            Actions.error("Nothing to refund");
            return;
        }
        if (Actions.run(() -> {
            transactions.inTransaction(dsl -> refunds.receive(dsl, last.platform(), List.of(new StoreNotification(
                    StoreNotification.Kind.REFUND, "demo-" + UUID.randomUUID(), last.storeTransactionId(), clock.instant()))));
            refunds.processDue(100, (event, failure) -> {
                throw failure;
            });
        }, "Refunded " + last.productId())) {
            render();
        }
    }

    // ---------------------------------------------------------------- banners

    private Component bannerCards() {
        List<BannerView> live = transactions.inTransaction(dsl -> banners.list(dsl, player.id().region(), clock.instant()));
        Map<String, Map<String, Integer>> pity = new TreeMap<>();
        transactions.inTransaction(dsl -> gacha.pity(dsl, player.id())).pools().forEach((pool, state) -> pity.put(pool.value(), counters(state)));
        Div cards = new Div();
        cards.addClassName("og-cards");
        PlayerTerms terms = terms();
        for (BannerView banner : live) {
            PullPricing pricing = transactions.inTransaction(dsl -> banners.pricing(dsl, banner.type())).orElse(null);
            Div card = new Div();
            card.addClassName("og-card");
            card.add(new H3(banner.banner().value()));
            card.add(new Div(new Span(banner.paused() ? "PAUSED" : banner.status().name()),
                    new Span(" · until " + Format.at(banner.endsAt()))));
            Span info = new Span("type " + banner.type() + ", rates " + banner.rates().ref() + ", pity pool " + banner.pityPool()
                    + " " + pity.getOrDefault(banner.pityPool().value(), Map.of()));
            info.addClassName("og-muted");
            card.add(new Div(info));
            if (pricing != null && !pricing.cost().isEmpty()) {
                Span cost = new Span("cost per pull: " + String.join(" or ", pricing.cost().stream()
                        .map(c -> c.amount() + " " + c.currency() + Format.estimate(terms.shown(c.currency(), c.amount()))).toList()));
                cost.addClassName("og-muted");
                card.add(new Div(cost));
                HorizontalLayout buttons = new HorizontalLayout();
                for (int count : pricing.pullCounts()) {
                    Button pull = new Button("Pull ×" + count, click -> pull(banner, count));
                    pull.addThemeVariants(ButtonVariant.PRIMARY);
                    pull.setEnabled(banner.available());
                    buttons.add(pull);
                }
                buttons.add(new Button("Odds", click -> odds(banner)));
                card.add(buttons);
                if (banner.available() && !banner.rates().table().table().targeted().isEmpty()) {
                    card.add(target(banner));
                }
            }
            cards.add(card);
        }
        if (live.isEmpty()) {
            cards.add(new Paragraph("No banners in this region. Import the example bundle, then approve and publish a rate table "
                    + "and a banner (as a second user)."));
        }
        return cards;
    }

    /** What the player aims at. Another choice starts its points again. */
    private Component target(BannerView banner) {
        BannerTarget now = transactions.inTransaction(dsl -> gacha.target(dsl, player.id(), banner.banner()));
        ComboBox<ItemId> target = new ComboBox<>("Target");
        target.setItems(now.choices().stream().flatMap(choice -> choice.items().stream()).distinct().toList());
        target.setItemLabelGenerator(ItemId::value);
        target.setClearButtonVisible(true);
        target.setValue(now.target());
        target.setHelperText(String.join(", ", now.choices().stream()
                .map(choice -> "points " + choice.points() + " of " + choice.pointsToGuarantee()).toList()));
        target.addValueChangeListener(change -> {
            Actions.run(() -> transactions.inPlayerTransaction(player.id(), tx -> gacha.chooseTarget(tx, banner.banner(), change.getValue())), "Target set");
            render();
        });
        return target;
    }

    private static Map<String, Integer> counters(PityState state) {
        Map<String, Integer> counters = new TreeMap<>();
        state.values().forEach((key, value) -> counters.put(key.value(), value));
        return counters;
    }

    private void odds(BannerView banner) {
        var disclosure = transactions.inTransaction(dsl -> banners.disclosure(dsl, banner.banner(), player.id().region(), clock.instant()));
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Odds: " + banner.banner());
        dialog.setWidth("60rem");
        dialog.add(disclosure.<Component>map(d -> new Markdown(d.markdown())).orElse(new Paragraph("No disclosure.")));
        dialog.getFooter().add(new Button("Close", click -> dialog.close()));
        dialog.open();
    }

    private void pull(BannerView banner, int count) {
        PullBatch batch = Actions.call(() -> transactions.inPlayerTransaction(player.id(), tx -> gacha.pull(tx, banner.banner(), count)), null);
        if (batch == null) {
            return;
        }
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(count + " pull" + (count == 1 ? "" : "s") + " on " + banner.banner());
        dialog.setWidth("64rem");
        Div rolls = new Div();
        rolls.addClassName("og-cards");
        for (PullResult pull : batch.pulls()) {
            rolls.add(roll(pull));
        }
        String paid = String.join(", ", batch.payments().stream().map(p -> p.pulls() + " × " + p.perPull().value() + " "
                + p.currency() + " (paid " + p.spend().paid().value() + ", free " + p.spend().free().value() + ")").toList());
        Paragraph payment = new Paragraph("Paid: " + paid);
        payment.addClassName("og-muted");
        dialog.add(payment, rolls);
        dialog.getFooter().add(new Button("Close", click -> dialog.close()));
        dialog.addOpenedChangeListener(change -> {
            if (!change.isOpened()) {
                render();
            }
        });
        dialog.open();
    }

    private Component roll(PullResult pull) {
        Div card = new Div();
        card.addClassNames("og-roll", "og-rarity-" + pull.rarity());
        card.add(new Div(new Span(stars(pull.rarity()) + (pull.featured() ? " · featured" : ""))));
        Span item = new Span(pull.item().value());
        item.getStyle().set("font-weight", "700");
        card.add(new Div(item));
        List<String> notes = new ArrayList<>();
        if (pull.acquisition() != null) {
            notes.add(pull.acquisition().outcome().name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ')
                    + " (" + pull.acquisition().copiesAfter() + ")");
        }
        if (pull.pityTriggered() != org.opengacha.engine.PityTrigger.NONE) {
            notes.add(pull.pityTriggered().name().toLowerCase(java.util.Locale.ROOT) + " pity");
        }
        for (RewardGrant reward : pull.rewards()) {
            notes.add("+" + reward.amount() + " " + (reward.currency() != null ? reward.currency() : reward.item()));
        }
        if (!notes.isEmpty()) {
            Span note = new Span(String.join(" · ", notes));
            note.addClassName("og-muted");
            card.add(new Div(note));
        }
        for (PullResult secondary : pull.secondary()) {
            if (secondary.rarity() <= 0 && secondary.rewards().isEmpty()) {
                continue; // a secondary roll that gave nothing
            }
            Div extra = new Div(new Span("↳ " + secondary.item().value() + " (" + secondary.rarity() + ")"
                    + (secondary.rewards().isEmpty() ? "" : " +" + String.join(", ", secondary.rewards().stream()
                            .map(r -> r.amount() + " " + (r.currency() != null ? r.currency() : r.item())).toList()))));
            extra.addClassName("og-secondary");
            card.add(extra);
        }
        return card;
    }

    private static String stars(int rarity) {
        return rarity <= 0 ? "–" : "★".repeat(Math.min(rarity, 10));
    }

    // ---------------------------------------------------------------- shops

    private Component shopOffers() {
        List<OfferView> offers = transactions.inTransaction(dsl -> shops.offers(dsl, player.id()));
        if (offers.isEmpty()) {
            return new Paragraph("No shops are published.");
        }
        Div cards = new Div();
        cards.addClassName("og-cards");
        PlayerTerms terms = terms();
        for (OfferView offer : offers) {
            Div card = new Div();
            card.addClassName("og-card");
            card.add(new H3(goods(offer.offer().goods())));
            Span price = new Span(offer.offer().price().amount() + " " + offer.offer().price().currency()
                    + Format.estimate(terms.shown(offer.offer().price().currency(), offer.offer().price().amount())));
            price.getStyle().set("font-weight", "600");
            Span detail = new Span(offer.shopId() + " v" + offer.version() + " · " + offer.offer().id() + " · "
                    + (offer.remaining() == null ? "no limit" : offer.remaining() + " left ("
                            + offer.offer().limit().reset().name().toLowerCase(java.util.Locale.ROOT) + ")"));
            detail.addClassName("og-muted");
            card.add(new Div(price), new Div(detail), buyControls(offer));
            cards.add(card);
        }
        return cards;
    }

    private static String goods(ShopDef.Goods goods) {
        return switch (goods) {
            case ShopDef.Goods.Item item -> item.count() + " × " + item.item();
            case ShopDef.Goods.Featured featured -> "pick a featured item of " + featured.banner();
            case ShopDef.Goods.Currency currency -> currency.amount() + " " + currency.currency();
        };
    }

    private Component buyControls(OfferView offer) {
        HorizontalLayout controls = new HorizontalLayout();
        controls.setAlignItems(FlexComponent.Alignment.BASELINE);
        controls.setWrap(true);
        ComboBox<ItemId> choice = new ComboBox<>();
        choice.setPlaceholder("choose");
        choice.setWidth("10rem");
        choice.setItemLabelGenerator(ItemId::value);
        if (!offer.choices().isEmpty()) {
            choice.setItems(offer.choices());
            choice.setValue(offer.choices().getFirst());
            controls.add(choice);
        }
        IntegerField quantity = new IntegerField();
        quantity.setValue(1);
        quantity.setMin(1);
        quantity.setWidth("5rem");
        Button buy = new Button("Buy", click -> {
            Purchase purchase = Actions.call(() -> transactions.inPlayerTransaction(player.id(), tx -> shops.buy(tx, offer.shopId(),
                    offer.offer().id(), offer.choices().isEmpty() ? null : choice.getValue(),
                    quantity.getValue() == null ? 1 : quantity.getValue())), null);
            if (purchase != null) {
                String got = purchase.item() != null
                        ? purchase.acquisitions().size() + " × " + purchase.item() + " (" + String.join(", ", purchase.acquisitions()
                                .stream().map(a -> a.outcome().name().toLowerCase(java.util.Locale.ROOT)).toList()) + ")"
                        : purchase.granted().granted().value() + " " + purchase.currency();
                Actions.call(() -> null, "Bought " + got);
                render();
            }
        });
        buy.setEnabled(offer.available());
        controls.add(quantity, buy);
        return controls;
    }

    // ---------------------------------------------------------------- mail, codes and chests

    private Component mail() {
        TextField code = new TextField("Promo code");
        Button redeem = new Button("Redeem", click -> {
            var redeemed = Actions.call(() -> transactions.inPlayerTransaction(player.id(), tx -> promoCodes.redeem(tx, code.getValue(), "WEB")), null);
            if (redeemed != null) {
                Actions.call(() -> null, "Got " + Format.rewards(redeemed.rewards()));
                render();
            }
        });
        HorizontalLayout form = new HorizontalLayout(code, redeem);
        form.setAlignItems(FlexComponent.Alignment.BASELINE);
        Div cards = new Div();
        cards.addClassName("og-cards");
        for (MailView mail : transactions.inTransaction(dsl -> mailbox.inbox(dsl, player.id()))) {
            Div card = new Div();
            card.addClassName("og-card");
            Span detail = new Span(Format.rewards(mail.attachments()) + (mail.expiresAt() == null ? "" : " · until " + Format.at(mail.expiresAt())));
            detail.addClassName("og-muted");
            Button claim = new Button(mail.claimedAt() != null ? "Claimed" : mail.attachments().isEmpty() ? "Dismiss" : "Claim", click -> {
                if (Actions.run(() -> transactions.inPlayerTransaction(player.id(), tx -> mailbox.claim(tx, mail.id())), null)) {
                    render();
                }
            });
            claim.setEnabled(mail.claimedAt() == null);
            card.add(new H3(mail.title()), new Div(new Span(mail.body())), new Div(detail), claim);
            cards.add(card);
        }
        return new VerticalLayout(form, cards);
    }

    /** Plays the game server: opens chests with loot of their own, as the first service allowed to grant. */
    private Component chests() {
        String service = transactions.inTransaction(catalog::grantSources).stream().filter(id -> id.startsWith("service:")).findFirst().orElse(null);
        var types = transactions.inTransaction(documents::dropTypes);
        if (service == null || types.isEmpty()) {
            return new Paragraph("Publish the drop types first; opening them also needs a grant source for a service.");
        }
        HorizontalLayout buttons = new HorizontalLayout();
        for (DropTypesDef.DropType type : types.get().types()) {
            if (!type.loot().isEmpty()) {
                buttons.add(new Button("Open " + type.id(), click -> drop(tx -> drops.open(tx, service, new SourceRef("demo-" + UUID.randomUUID()),
                        type.id(), List.of(), new Actor(service)))));
            }
        }
        Div cards = new Div();
        cards.addClassName("og-cards");
        for (DropView drop : transactions.inTransaction(dsl -> drops.history(dsl, player.id(), 20))) {
            Div card = new Div();
            card.addClassName("og-card");
            Span state = new Span(drop.state() + " · if left behind: " + drop.onAbandon());
            state.addClassName("og-muted");
            card.add(new H3(drop.type()), new Div(new Span(Format.rewards(drop.contents()))), new Div(state));
            if (drop.state() == DropView.State.OPEN) {
                card.add(new HorizontalLayout(new Button("Pick up", click -> drop(tx -> drops.claim(tx, drop.id(), service))),
                        new Button("Leave behind", click -> drop(tx -> drops.abandon(tx, drop.id(), service)))));
            }
            cards.add(card);
        }
        return new VerticalLayout(buttons, cards);
    }

    private void drop(PlayerWork<DropView> work) {
        if (Actions.run(() -> transactions.inPlayerTransaction(player.id(), work), null)) {
            render();
        }
    }

    // ---------------------------------------------------------------- collection

    private Component collection() {
        List<OwnedItem> items = transactions.inTransaction(dsl -> inventory.items(dsl, player.id()));
        Div cards = new Div();
        cards.addClassName("og-cards");
        for (OwnedItem item : items) {
            Div card = new Div();
            card.addClassNames("og-roll", "og-rarity-" + item.rarity());
            card.add(new Div(new Span(stars(item.rarity()))), new Div(new Span(item.item().value())),
                    new Div(new Span("× " + item.copies())));
            cards.add(card);
        }
        if (items.isEmpty()) {
            cards.add(new Paragraph("Nothing yet."));
        }
        return cards;
    }
}
