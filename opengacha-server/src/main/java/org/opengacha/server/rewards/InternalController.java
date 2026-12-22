package org.opengacha.server.rewards;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.rewards.Drops;
import org.opengacha.rewards.GrantLine;
import org.opengacha.rewards.GrantOutcome;
import org.opengacha.rewards.GrantRequest;
import org.opengacha.rewards.Grants;
import org.opengacha.rewards.MailRequest;
import org.opengacha.rewards.Mailbox;
import org.opengacha.server.rewards.RewardsApi.Drop;
import org.opengacha.server.rewards.RewardsApi.DropsResponse;
import org.opengacha.server.rewards.RewardsApi.InternalDrop;
import org.opengacha.server.rewards.RewardsApi.InternalDropAction;
import org.opengacha.server.rewards.RewardsApi.InternalGrant;
import org.opengacha.server.rewards.RewardsApi.InternalGrantResponse;
import org.opengacha.server.rewards.RewardsApi.InternalMail;
import org.opengacha.server.rewards.RewardsApi.InternalMailResponse;
import org.opengacha.server.rewards.RewardsApi.Line;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What other game services use (design §11.8): direct grants, mail, and drops. A service acts as
 * its own grant source, so its policy limits everything here; {@code source_ref} makes each call
 * safe to repeat.
 */
@RestController
@RequestMapping("/internal")
class InternalController {

    private final TransactionRunner transactions;
    private final Grants grants;
    private final Mailbox mailbox;
    private final Drops drops;

    InternalController(TransactionRunner transactions, Grants grants, Mailbox mailbox, Drops drops) {
        this.transactions = transactions;
        this.grants = grants;
        this.mailbox = mailbox;
        this.drops = drops;
    }

    @PostMapping("/grants")
    InternalGrantResponse grant(@RequestBody InternalGrant request) {
        AuthenticatedService service = AuthenticatedService.current();
        if (request.source() != null && !request.source().equals(service.source())) {
            throw new DomainException(new DomainError.Forbidden("This service grants as " + service.source() + " only"));
        }
        GrantRequest grant = request(service, request.sourceRef(), Line.read(request.items()), request.reason());
        GrantOutcome outcome = transactions.inPlayerTransaction(player(request.playerId()), tx -> grants.grant(tx, grant));
        return new InternalGrantResponse(outcome.grantId(), outcome.replayed());
    }

    @PostMapping("/mail")
    InternalMailResponse mail(@RequestBody InternalMail request) {
        AuthenticatedService service = AuthenticatedService.current();
        MailRequest mail = new MailRequest(request(service, request.sourceRef(), Line.read(request.items()), request.reason()),
                request.title() == null ? "" : request.title(), request.body() == null ? "" : request.body(), request.expiresAt());
        return new InternalMailResponse(transactions.inPlayerTransaction(player(request.playerId()), tx -> mailbox.send(tx, mail)).toString());
    }

    /** Opens a chest or drops something. The answer to a repeated call is the first result, as it stands now. */
    @PostMapping("/drops")
    Drop open(@RequestBody InternalDrop request) {
        AuthenticatedService service = AuthenticatedService.current();
        String type = request.type();
        if (type == null) {
            throw new DomainException(new DomainError.Validation("type", "is required"));
        }
        SourceRef ref = ref(request.sourceRef());
        List<GrantLine> items = Line.read(request.items());
        return Drop.of(transactions.inPlayerTransaction(player(request.playerId()),
                tx -> drops.open(tx, service.source(), ref, type, items, service.actor())));
    }

    /** What the player still has lying around, for a scene that loads. */
    @GetMapping("/drops")
    DropsResponse openDrops(@RequestParam("player_id") String playerId) {
        AuthenticatedService.current();
        PlayerId player = player(playerId);
        return new DropsResponse(transactions.inTransaction(dsl -> drops.open(dsl, player)).stream().map(Drop::of).toList());
    }

    /** The player picked it up; the service has checked that they are near. */
    @PostMapping("/drops/{id}/claim")
    Drop claim(@PathVariable String id, @RequestBody InternalDropAction request) {
        AuthenticatedService service = AuthenticatedService.current();
        UUID drop = RewardsController.dropId(id);
        return Drop.of(transactions.inPlayerTransaction(player(request.playerId()), tx -> drops.claim(tx, drop, service.source())));
    }

    /** The player left it behind, or the entity despawned. */
    @PostMapping("/drops/{id}/abandon")
    Drop abandon(@PathVariable String id, @RequestBody InternalDropAction request) {
        AuthenticatedService service = AuthenticatedService.current();
        UUID drop = RewardsController.dropId(id);
        return Drop.of(transactions.inPlayerTransaction(player(request.playerId()), tx -> drops.abandon(tx, drop, service.source())));
    }

    private static GrantRequest request(AuthenticatedService service, @Nullable String ref, List<GrantLine> lines, @Nullable String reason) {
        return new GrantRequest(service.source(), ref(ref), lines, service.actor(), null, reason, null);
    }

    /** References this server makes itself, such as {@code mail:<id>}, must not be taken by a service. */
    private static SourceRef ref(@Nullable String ref) {
        if (ref != null && (ref.startsWith("mail:") || ref.startsWith("drop:"))) {
            throw new DomainException(new DomainError.Validation("source_ref", "must not start with mail: or drop:"));
        }
        try {
            return new SourceRef(java.util.Objects.requireNonNull(ref, "is required"));
        } catch (RuntimeException e) {
            throw new DomainException(new DomainError.Validation("source_ref", e.getMessage()));
        }
    }

    private static PlayerId player(@Nullable String id) {
        try {
            return new PlayerId(Long.parseLong(String.valueOf(id)));
        } catch (IllegalArgumentException e) {
            throw new DomainException(new DomainError.Validation("player_id", "is not a player ID"));
        }
    }
}
