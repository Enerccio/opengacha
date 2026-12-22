package org.opengacha.server.rewards;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.IdempotencyKey;
import org.opengacha.persistence.IdempotencyStore;
import org.opengacha.persistence.RequestHash;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.promo.AttemptLimiter;
import org.opengacha.promo.PromoCodes;
import org.opengacha.rewards.Drops;
import org.opengacha.rewards.Mailbox;
import org.opengacha.server.account.AuthenticatedPlayer;
import org.opengacha.server.pricing.MoneyContexts;
import org.opengacha.server.rewards.RewardsApi.Drop;
import org.opengacha.server.rewards.RewardsApi.DropsResponse;
import org.opengacha.server.rewards.RewardsApi.Mail;
import org.opengacha.server.rewards.RewardsApi.MailResponse;
import org.opengacha.server.rewards.RewardsApi.RedeemRequest;
import org.opengacha.server.rewards.RewardsApi.RedeemResponse;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** The player's inbox, promo codes, and drops waiting to be picked up. */
@RestController
class RewardsController {

    private final TransactionRunner transactions;
    private final IdempotencyStore idempotency;
    private final Mailbox mailbox;
    private final PromoCodes promoCodes;
    private final AttemptLimiter attempts;
    private final Drops drops;
    private final JsonMapper json;

    RewardsController(TransactionRunner transactions, IdempotencyStore idempotency, Mailbox mailbox, PromoCodes promoCodes,
            AttemptLimiter attempts, Drops drops, JsonMapper json) {
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.mailbox = mailbox;
        this.promoCodes = promoCodes;
        this.attempts = attempts;
        this.drops = drops;
        this.json = json;
    }

    @GetMapping("/me/mail")
    MailResponse mail() {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return new MailResponse(transactions.inTransaction(dsl -> mailbox.inbox(dsl, player.player())).stream().map(Mail::of).toList());
    }

    /** Takes the attachments, or dismisses a mail without any. Repeating it is harmless. */
    @PostMapping("/me/mail/{id}/claim")
    Mail claimMail(@PathVariable String id) {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return Mail.of(transactions.inPlayerTransaction(player.player(), tx -> mailbox.claim(tx, id)));
    }

    /**
     * Redeems a code. Wrong codes are counted per player and per address; too many lock both out
     * for a while ({@code 429}).
     */
    @PostMapping(path = "/promo/redeem", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> redeem(@RequestBody RedeemRequest request, HttpServletRequest http) {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        if (request.code() == null || request.code().isBlank() || request.code().length() > 100) {
            throw new DomainException(new DomainError.Validation("code", "is required"));
        }
        IdempotencyKey key;
        try {
            key = new IdempotencyKey(request.idempotencyKey());
        } catch (RuntimeException e) {
            throw new DomainException(new DomainError.Validation("idempotency_key", e.getMessage()));
        }
        String code = request.code();
        var store = MoneyContexts.current().platform();
        String platform = store == null ? null : store.name();
        String byPlayer = "player:" + player.player();
        String byAddress = "address:" + http.getRemoteAddr();
        attempts.check(byPlayer);
        attempts.check(byAddress);
        try {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(transactions.inPlayerTransaction(player.player(),
                    tx -> idempotency.execute(tx, key, RequestHash.of("promo/redeem\n" + code),
                            () -> json.writeValueAsString(RedeemResponse.of(promoCodes.redeem(tx, code, platform))))));
        } catch (DomainException e) {
            if (e.error() instanceof DomainError.NotFound) {
                attempts.failed(byPlayer);
                attempts.failed(byAddress);
            }
            throw e;
        }
    }

    @GetMapping("/me/drops")
    DropsResponse drops() {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return new DropsResponse(transactions.inTransaction(dsl -> drops.open(dsl, player.player())).stream().map(Drop::of).toList());
    }

    /** Picks a drop up, for types that leave that to the client. */
    @PostMapping("/me/drops/{id}/claim")
    Drop claimDrop(@PathVariable String id) {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        UUID drop = dropId(id);
        return Drop.of(transactions.inPlayerTransaction(player.player(), tx -> drops.claimByPlayer(tx, drop)));
    }

    static UUID dropId(@Nullable String id) {
        try {
            return UUID.fromString(String.valueOf(id));
        } catch (IllegalArgumentException e) {
            throw new DomainException(new DomainError.NotFound("Drop", String.valueOf(id)));
        }
    }
}
