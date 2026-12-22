package org.opengacha.server.admin;

import static org.opengacha.server.admin.AdminApi.constant;
import static org.opengacha.server.admin.AdminApi.invalid;
import static org.opengacha.server.admin.AdminApi.required;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.account.Account;
import org.opengacha.account.AccountAdministration;
import org.opengacha.account.AccountClass;
import org.opengacha.account.Accounts;
import org.opengacha.account.AgeStatus;
import org.opengacha.admin.AdminGrants;
import org.opengacha.admin.PlayerDirectory;
import org.opengacha.admin.Proposal;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.gacha.Gacha;
import org.opengacha.inventory.Inventory;
import org.opengacha.payments.Payments;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.rewards.Drops;
import org.opengacha.rewards.Mailbox;
import org.opengacha.server.admin.AdminApi.AccountUpdate;
import org.opengacha.server.admin.AdminApi.GrantBody;
import org.opengacha.server.admin.AdminApi.GrantResult;
import org.opengacha.server.admin.AdminApi.History;
import org.opengacha.server.admin.AdminApi.Line;
import org.opengacha.server.admin.AdminApi.MailBody;
import org.opengacha.server.admin.AdminApi.PlayerDetail;
import org.opengacha.server.admin.AdminApi.PlayerInfo;
import org.opengacha.server.admin.AdminApi.PlayersResponse;
import org.opengacha.server.admin.AdminApi.ProposalInfo;
import org.opengacha.server.admin.AdminApi.ProposalsResponse;
import org.opengacha.server.admin.AdminApi.Reason;
import org.opengacha.shop.Shops;
import org.opengacha.wallet.Wallet;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Players: finding them, everything that happened to them, grants, mail and account changes. */
@RestController
@RequestMapping("/admin")
class AdminPlayersController {

    private static final int MAX_LIMIT = 500;

    /** The parts of a player's history. */
    enum Part { LEDGER, ITEMS, PULLS, PURCHASES, STORE_PURCHASES, MAIL, DROPS, ACCOUNT_CHANGES }

    private final TransactionRunner transactions;
    private final PlayerDirectory directory;
    private final Accounts accounts;
    private final AccountAdministration administration;
    private final Wallet wallet;
    private final Inventory inventory;
    private final Gacha gacha;
    private final Shops shops;
    private final Payments payments;
    private final Mailbox mailbox;
    private final Drops drops;
    private final AdminGrants grants;
    private final AdminProperties properties;

    AdminPlayersController(TransactionRunner transactions, PlayerDirectory directory, Accounts accounts, AccountAdministration administration,
            Wallet wallet, Inventory inventory, Gacha gacha, Shops shops, Payments payments, Mailbox mailbox, Drops drops, AdminGrants grants,
            AdminProperties properties) {
        this.transactions = transactions;
        this.directory = directory;
        this.accounts = accounts;
        this.administration = administration;
        this.wallet = wallet;
        this.inventory = inventory;
        this.gacha = gacha;
        this.shops = shops;
        this.payments = payments;
        this.mailbox = mailbox;
        this.drops = drops;
        this.grants = grants;
        this.properties = properties;
    }

    /** By ID or display name; the newest players without a search text. */
    @GetMapping("/players")
    PlayersResponse players(@RequestParam(name = "q", required = false) @Nullable String text, @RequestParam(defaultValue = "50") int limit) {
        return new PlayersResponse(transactions.inTransaction(dsl -> text == null || text.isBlank() ? directory.newest(dsl, limit(limit))
                : directory.search(dsl, text, limit(limit))).stream().map(PlayerInfo::of).toList());
    }

    @GetMapping("/players/{id}")
    PlayerDetail player(@PathVariable String id) {
        PlayerId player = playerId(id);
        return transactions.inTransaction(dsl -> {
            Account account = accounts.find(dsl, player).orElseThrow(() -> notFound(id));
            Map<String, Map<String, Integer>> pity = new TreeMap<>();
            gacha.pity(dsl, player).pools().forEach((pool, state) -> {
                Map<String, Integer> counters = new TreeMap<>();
                state.values().forEach((key, value) -> counters.put(key.value(), value));
                pity.put(pool.value(), counters);
            });
            return PlayerDetail.of(account, wallet.balances(dsl, player, Duration.ZERO), pity);
        });
    }

    @GetMapping("/players/{id}/{part}")
    History<?> history(@PathVariable String id, @PathVariable String part, @RequestParam(defaultValue = "100") int limit) {
        PlayerId player = playerId(id);
        Part of = constant(Part.class, part, "part");
        int max = limit(limit);
        return transactions.inTransaction(dsl -> {
            if (accounts.find(dsl, player).isEmpty()) {
                throw notFound(id);
            }
            List<?> entries = switch (of) {
                case LEDGER -> wallet.history(dsl, player, max).stream().map(AdminApi.Ledger::of).toList();
                case ITEMS -> inventory.items(dsl, player).stream().map(AdminApi.Item::of).toList();
                case PULLS -> gacha.history(dsl, player, max).stream().map(AdminApi.Pull::of).toList();
                case PURCHASES -> shops.history(dsl, player, max).stream().map(AdminApi.ShopPurchase::of).toList();
                case STORE_PURCHASES -> payments.history(dsl, player, max).stream().map(AdminApi.StorePurchase::of).toList();
                case MAIL -> mailbox.inbox(dsl, player).stream().map(AdminApi.Mail::of).toList();
                case DROPS -> drops.history(dsl, player, max).stream().map(AdminApi.Drop::of).toList();
                case ACCOUNT_CHANGES -> administration.history(dsl, player).stream().map(AdminApi.Change::of).toList().reversed();
            };
            return new History<>(entries);
        });
    }

    /** Changes what is given and leaves the rest. All of it happens, or nothing. */
    @PostMapping("/players/{id}/account")
    PlayerDetail update(@PathVariable String id, @RequestBody AccountUpdate request) {
        Actor actor = AuthenticatedAdmin.current().actor();
        String reason = required(request.reason(), "reason");
        AccountClass accountClass = request.accountClass() == null ? null : constant(AccountClass.class, request.accountClass(), "account_class");
        AgeStatus age = request.ageStatus() == null ? null : constant(AgeStatus.class, request.ageStatus(), "age_status");
        transactions.inPlayerTransaction(playerId(id), tx -> {
            if (accountClass != null) {
                administration.changeClass(tx, accountClass, actor, reason);
            }
            if (request.jurisdiction() != null) { // empty clears it
                administration.setJurisdiction(tx, request.jurisdiction().isBlank() ? null : request.jurisdiction(), actor, reason);
            }
            if (age != null || request.guardianConsent() != null) {
                Account now = accounts.find(tx.dsl(), tx.playerId()).orElseThrow();
                administration.setAgeStatus(tx, age == null ? now.ageStatus() : age,
                        request.guardianConsent() == null ? now.guardianConsent() : request.guardianConsent(), actor, reason);
            }
            if (request.disabled() != null) {
                if (request.disabled()) {
                    administration.disable(tx, actor, reason);
                } else {
                    administration.enable(tx, actor, reason);
                }
            }
            if (request.flagged() != null) {
                if (request.flagged()) {
                    administration.flag(tx, actor, reason);
                } else {
                    administration.clearFlag(tx, actor, reason);
                }
            }
            return null;
        });
        return player(id);
    }

    // ---------------------------------------------------------------- grants and mail

    @PostMapping("/players/{id}/grants")
    GrantResult grant(@PathVariable String id, @RequestBody GrantBody body) {
        AuthenticatedAdmin admin = AuthenticatedAdmin.current();
        PlayerId player = playerId(id);
        AdminGrants.Request request = new AdminGrants.Request(Line.read(body.items()), body.reason(), body.ticketRef());
        if (Boolean.TRUE.equals(body.propose())) {
            return proposed(transactions.inPlayerTransaction(player, tx -> grants.propose(tx, request, null, admin.actor())));
        }
        String ref = required(body.sourceRef(), "source_ref");
        var outcome = transactions.inPlayerTransaction(player, tx -> grants.grant(tx, ref, request, admin.actor(), properties.limits(admin.roles())));
        return new GrantResult(outcome.grantId(), null, null, outcome.replayed());
    }

    @PostMapping("/players/{id}/mail")
    GrantResult mail(@PathVariable String id, @RequestBody MailBody body) {
        AuthenticatedAdmin admin = AuthenticatedAdmin.current();
        PlayerId player = playerId(id);
        AdminGrants.Request request = new AdminGrants.Request(Line.read(body.items()), body.reason(), body.ticketRef());
        AdminGrants.Text text = new AdminGrants.Text(required(body.title(), "title"), body.body() == null ? "" : body.body(), body.expiresAt());
        if (Boolean.TRUE.equals(body.propose())) {
            return proposed(transactions.inPlayerTransaction(player, tx -> grants.propose(tx, request, text, admin.actor())));
        }
        String ref = required(body.sourceRef(), "source_ref");
        UUID mail = transactions.inPlayerTransaction(player, tx -> grants.mail(tx, ref, request, text, admin.actor(), properties.limits(admin.roles())));
        return new GrantResult(null, mail, null, false);
    }

    private static GrantResult proposed(Proposal proposal) {
        return new GrantResult(null, null, proposal.id(), false);
    }

    /** The proposals waiting for a decision, oldest first; with {@code all=true} every one, newest first. */
    @GetMapping("/proposals")
    ProposalsResponse proposals(@RequestParam(defaultValue = "false") boolean all, @RequestParam(defaultValue = "100") int limit) {
        return new ProposalsResponse(transactions.inTransaction(dsl -> all ? grants.all(dsl, limit(limit)) : grants.open(dsl)).stream()
                .map(ProposalInfo::of).toList());
    }

    @PostMapping("/proposals/{id}/approve")
    ProposalInfo approve(@PathVariable String id) {
        return ProposalInfo.of(grants.approve(proposalId(id), AuthenticatedAdmin.current().actor()));
    }

    /** Turns a proposal down. Anyone may take back their own; those of others need the ADMIN role. */
    @PostMapping("/proposals/{id}/reject")
    ProposalInfo reject(@PathVariable String id, @RequestBody(required = false) @Nullable Reason request) {
        AuthenticatedAdmin admin = AuthenticatedAdmin.current();
        UUID proposal = proposalId(id);
        return ProposalInfo.of(transactions.inTransaction(dsl -> {
            if (!admin.roles().contains(AdminRole.ADMIN) && !grants.proposal(dsl, proposal).proposedBy().equals(admin.actor().id())) {
                throw new DomainException(new DomainError.Forbidden("Your role can only take back your own proposals"));
            }
            return grants.reject(dsl, proposal, admin.actor(), request == null ? null : request.reason());
        }));
    }

    static int limit(int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw invalid("limit", "must be between 1 and " + MAX_LIMIT);
        }
        return limit;
    }

    static PlayerId playerId(String id) {
        try {
            return new PlayerId(Long.parseLong(id));
        } catch (IllegalArgumentException e) {
            throw invalid("player_id", "is not a player ID");
        }
    }

    private static UUID proposalId(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new DomainException(new DomainError.NotFound("Proposal", id));
        }
    }

    private static DomainException notFound(String id) {
        return new DomainException(new DomainError.NotFound("Player", id));
    }
}
