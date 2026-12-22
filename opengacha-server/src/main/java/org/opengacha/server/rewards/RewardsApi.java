package org.opengacha.server.rewards;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.promo.Redemption;
import org.opengacha.rewards.DropView;
import org.opengacha.rewards.GrantLine;
import org.opengacha.rewards.MailView;

/** Request and response bodies of mail, promo codes, drops and the internal API. */
final class RewardsApi {

    private RewardsApi() {}

    /** An amount of a currency, or copies of an item. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Line(@Nullable String currency, @Nullable String item, @Nullable Long amount) {

        static List<Line> of(List<GrantLine> lines) {
            return lines.stream().map(line -> switch (line) {
                case GrantLine.Currency c -> new Line(c.currency().value(), null, c.amount());
                case GrantLine.Item i -> new Line(null, i.item().value(), (long) i.copies());
            }).toList();
        }

        static List<GrantLine> read(@Nullable List<Line> lines) {
            return lines == null ? List.of() : lines.stream().map(Line::read).toList();
        }

        private GrantLine read() {
            if ((currency == null) == (item == null) || amount == null) {
                throw invalid("each item needs an amount and either a currency or an item");
            }
            try {
                return currency != null ? new GrantLine.Currency(new CurrencyId(currency), amount)
                        : new GrantLine.Item(new ItemId(item), Math.toIntExact(amount));
            } catch (IllegalArgumentException | ArithmeticException e) {
                throw invalid(e.getMessage());
            }
        }

        private static DomainException invalid(String message) {
            return new DomainException(new DomainError.Validation("items", message));
        }
    }

    record MailResponse(List<Mail> mail) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Mail(@JsonProperty("mail_id") String id, String title, String body, List<Line> attachments,
            @JsonProperty("sent_at") Instant sentAt, @JsonProperty("expires_at") @Nullable Instant expiresAt,
            @JsonProperty("claimed_at") @Nullable Instant claimedAt) {
        static Mail of(MailView mail) {
            return new Mail(mail.id(), mail.title(), mail.body(), Line.of(mail.attachments()), mail.sentAt(), mail.expiresAt(), mail.claimedAt());
        }
    }

    record RedeemRequest(@Nullable String code, @JsonProperty("idempotency_key") @Nullable String idempotencyKey) {}

    record RedeemResponse(@JsonProperty("campaign_id") String campaign, List<Line> rewards, @JsonProperty("redeemed_at") Instant redeemedAt) {
        static RedeemResponse of(Redemption redemption) {
            return new RedeemResponse(redemption.campaign(), Line.of(redemption.rewards()), redemption.redeemedAt());
        }
    }

    record DropsResponse(List<Drop> drops) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Drop(@JsonProperty("drop_id") String id, String type, String state, List<Line> contents, @JsonProperty("on_abandon") String onAbandon,
            @JsonProperty("opened_at") Instant openedAt, @JsonProperty("abandon_at") @Nullable Instant abandonAt,
            @JsonProperty("closed_at") @Nullable Instant closedAt) {
        static Drop of(DropView drop) {
            return new Drop(drop.id().toString(), drop.type(), drop.state().name().toLowerCase(Locale.ROOT), Line.of(drop.contents()),
                    drop.onAbandon().name().toLowerCase(Locale.ROOT), drop.openedAt(), drop.abandonAt(), drop.closedAt());
        }
    }

    // ---------------------------------------------------------------- internal

    /** @param source may be left out; a service can only name itself */
    record InternalGrant(@Nullable String source, @JsonProperty("source_ref") @Nullable String sourceRef,
            @JsonProperty("player_id") @Nullable String playerId, @Nullable List<Line> items, @Nullable String reason) {}

    record InternalGrantResponse(@JsonProperty("grant_id") long grantId, boolean replayed) {}

    record InternalMail(@JsonProperty("source_ref") @Nullable String sourceRef, @JsonProperty("player_id") @Nullable String playerId,
            @Nullable String title, @Nullable String body, @Nullable List<Line> items, @JsonProperty("expires_at") @Nullable Instant expiresAt,
            @Nullable String reason) {}

    record InternalMailResponse(@JsonProperty("mail_id") String mailId) {}

    record InternalDrop(@JsonProperty("source_ref") @Nullable String sourceRef, @JsonProperty("player_id") @Nullable String playerId,
            @Nullable String type, @Nullable List<Line> items) {}

    record InternalDropAction(@JsonProperty("player_id") @Nullable String playerId) {}
}
