package org.opengacha.server.admin;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.opengacha.account.Account;
import org.opengacha.account.AccountChange;
import org.opengacha.admin.PlayerSummary;
import org.opengacha.admin.Proposal;
import org.opengacha.admin.RateChange;
import org.opengacha.admin.VersionSummary;
import org.opengacha.audit.EventLog;
import org.opengacha.catalog.ImportReport;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.gacha.PullSummary;
import org.opengacha.inventory.OwnedItem;
import org.opengacha.rewards.Campaign;
import org.opengacha.rewards.DropView;
import org.opengacha.rewards.GrantLine;
import org.opengacha.rewards.MailView;
import org.opengacha.wallet.BalanceView;
import org.opengacha.wallet.LedgerEntry;

/** Request and response bodies of the admin API. */
final class AdminApi {

    private AdminApi() {}

    static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    static DomainException invalid(String field, String message) {
        return new DomainException(new DomainError.Validation(field, message));
    }

    static <T> T required(@Nullable T value, String field) {
        if (value == null || value instanceof String text && text.isBlank()) {
            throw invalid(field, "is required");
        }
        return value;
    }

    /** Reads a lower-case constant, such as {@code drop_types}. */
    static <E extends Enum<E>> E constant(Class<E> type, @Nullable String text, String field) {
        for (E constant : type.getEnumConstants()) {
            if (lower(constant).equals(text)) {
                return constant;
            }
        }
        throw invalid(field, "must be one of " + String.join(", ", java.util.Arrays.stream(type.getEnumConstants()).map(AdminApi::lower).toList()));
    }

    // ---------------------------------------------------------------- shared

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
                throw invalid("items", "each needs an amount and either a currency or an item");
            }
            try {
                return currency != null ? new GrantLine.Currency(new CurrencyId(currency), amount)
                        : new GrantLine.Item(new ItemId(item), Math.toIntExact(amount));
            } catch (IllegalArgumentException | ArithmeticException e) {
                throw invalid("items", String.valueOf(e.getMessage()));
            }
        }
    }

    record Me(String name, List<String> roles, @JsonProperty("daily_limits") @Nullable Map<String, Long> dailyLimits) {}

    // ---------------------------------------------------------------- catalog

    record ConfigFile(@Nullable String name, @Nullable String content) {}

    record ImportRequest(@Nullable List<ConfigFile> files) {}

    record ImportResponse(List<String> created, List<String> updated, int unchanged, List<String> deprecated) {
        static ImportResponse of(ImportReport report) {
            return new ImportResponse(report.created(), report.updated(), report.unchanged().size(), report.deprecated());
        }
    }

    record Versions(List<Version> versions) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Version(String id, @Nullable Integer version, String state, String detail, @JsonProperty("authored_by") String authoredBy,
            @JsonProperty("authored_at") Instant authoredAt, @JsonProperty("approved_by") @Nullable String approvedBy,
            @JsonProperty("approved_at") @Nullable Instant approvedAt, @JsonProperty("published_by") @Nullable String publishedBy,
            @JsonProperty("published_at") @Nullable Instant publishedAt) {
        static Version of(VersionSummary v) {
            return new Version(v.id(), v.version() == 0 ? null : v.version(), v.state().toLowerCase(Locale.ROOT), v.detail(), v.authoredBy(),
                    v.authoredAt(), v.approvedBy(), v.approvedAt(), v.publishedBy(), v.publishedAt());
        }
    }

    /** @param confirmation why a rate table that is worse for players is accepted; only when publishing one */
    record VersionAction(@Nullable String id, @Nullable Integer version, @Nullable String confirmation) {}

    record BannerRegions(List<BannerRegion> regions) {}

    record BannerRegion(String region, String status, boolean paused, @JsonProperty("starts_at") Instant startsAt,
            @JsonProperty("ends_at") Instant endsAt, @JsonProperty("rate_table") String rateTable) {}

    record BannerAction(@Nullable String region, @Nullable String reason, @JsonProperty("starts_at") @Nullable Instant startsAt,
            @JsonProperty("ends_at") @Nullable Instant endsAt) {}

    /** @param effectiveFrom when the new rates start; as soon as it is approved if omitted */
    record RateChangeRequest(@Nullable String region, @JsonProperty("rate_table") @Nullable String table, @Nullable Integer version,
            @JsonProperty("effective_from") @Nullable Instant effectiveFrom, @Nullable String reason) {}

    /** @param confirmation why rates that are worse for players are accepted; only when approving such a change */
    record RateChangeDecision(@Nullable String confirmation, @Nullable String reason) {}

    record RateChangesResponse(@JsonProperty("rate_changes") List<RateChangeInfo> changes) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record RateChangeInfo(@JsonProperty("rate_change_id") UUID id, String banner, String region, @JsonProperty("rate_table") String table, int version,
            @JsonProperty("effective_from") @Nullable Instant effectiveFrom, String reason, String state, List<String> unfavourable,
            @JsonProperty("proposed_by") String proposedBy, @JsonProperty("proposed_at") Instant proposedAt,
            @JsonProperty("decided_by") @Nullable String decidedBy, @JsonProperty("decided_at") @Nullable Instant decidedAt,
            @JsonProperty("decision_reason") @Nullable String decisionReason) {
        static RateChangeInfo of(RateChange c) {
            return new RateChangeInfo(c.id(), c.banner().value(), c.region(), c.table().id(), c.table().version(), c.effectiveFrom(), c.reason(),
                    lower(c.state()), c.unfavourable(), c.proposedBy(), c.proposedAt(), c.decidedBy(), c.decidedAt(), c.decisionReason());
        }
    }

    record CampaignsResponse(List<CampaignInfo> campaigns) {}

    /** @param used how often it was claimed or redeemed */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CampaignInfo(String id, String kind, String state, List<Line> rewards, @Nullable Instant from, Instant until, String author,
            @Nullable String approver, int used, @JsonProperty("cancel_reason") @Nullable String cancelReason) {
        static CampaignInfo of(Campaign c, int used) {
            return new CampaignInfo(c.id(), lower(c.definition().kind()), lower(c.state()), Line.of(GrantLine.of(c.definition().rewards())),
                    c.definition().from(), c.definition().until(), c.author().id(), c.approver() == null ? null : c.approver().id(), used,
                    c.cancelReason());
        }
    }

    record Reason(@Nullable String reason) {}

    record CodesRequest(@Nullable Integer count) {}

    record CodesResponse(List<String> codes) {}

    // ---------------------------------------------------------------- players

    record PlayersResponse(List<PlayerInfo> players) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PlayerInfo(@JsonProperty("player_id") String id, String region, @JsonProperty("account_class") String accountClass,
            @JsonProperty("display_name") @Nullable String displayName, @JsonProperty("created_at") Instant createdAt) {
        static PlayerInfo of(PlayerSummary p) {
            return new PlayerInfo(String.valueOf(p.id().value()), p.region(), p.accountClass().toLowerCase(Locale.ROOT), p.displayName(), p.createdAt());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PlayerDetail(@JsonProperty("player_id") String id, @JsonProperty("region_id") int region,
            @JsonProperty("account_class") String accountClass, @JsonProperty("display_name") @Nullable String displayName,
            @Nullable String jurisdiction, @JsonProperty("store_country") @Nullable String storeCountry, @JsonProperty("age_status") String ageStatus,
            @JsonProperty("guardian_consent") boolean guardianConsent, @JsonProperty("paid_random_opt_out") boolean paidRandomOptOut,
            @JsonProperty("created_at") Instant createdAt, @JsonProperty("disabled_at") @Nullable Instant disabledAt,
            @JsonProperty("flagged_at") @Nullable Instant flaggedAt, List<Balance> balances, Map<String, Map<String, Integer>> pity) {
        static PlayerDetail of(Account a, List<BalanceView> balances, Map<String, Map<String, Integer>> pity) {
            return new PlayerDetail(String.valueOf(a.id().value()), a.region().value(), lower(a.accountClass()), a.displayName(), a.jurisdiction(),
                    a.storeCountry(), lower(a.ageStatus()), a.guardianConsent(), a.paidRandomOptOut(), a.createdAt(), a.disabledAt(), a.flaggedAt(),
                    balances.stream().map(Balance::of).toList(), pity);
        }
    }

    record Balance(String currency, long amount, long paid, long free, long debt) {
        static Balance of(BalanceView b) {
            return new Balance(b.currency().value(), b.amount().value(), b.paid().value(), b.free().value(), b.debt().value());
        }
    }

    /** One page of a player's history, newest first. */
    record History<T>(List<T> entries) {}

    record Ledger(@JsonProperty("entry_id") long id, String currency, long delta, @JsonProperty("balance_after") long balanceAfter, String reason,
            @JsonProperty("source_type") String sourceType, @JsonProperty("source_ref") String sourceRef, Instant at) {
        static Ledger of(LedgerEntry e) {
            return new Ledger(e.entryId(), e.currency().value(), e.delta(), e.balanceAfter(), lower(e.reason()), lower(e.sourceType()),
                    e.sourceRef().value(), e.createdAt());
        }
    }

    record Item(String item, String category, int rarity, int copies, @JsonProperty("first_acquired_at") Instant firstAcquiredAt) {
        static Item of(OwnedItem i) {
            return new Item(i.item().value(), i.category(), i.rarity(), i.copies(), i.firstAcquiredAt());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Pull(@JsonProperty("pull_id") UUID id, @JsonProperty("batch_id") UUID batch, @JsonProperty("parent_pull_id") @Nullable UUID parent,
            String banner, String kind, String item, int rarity, boolean featured, String pity, @Nullable String outcome, Instant at) {
        static Pull of(PullSummary p) {
            return new Pull(p.pullId(), p.batchId(), p.parentPullId(), p.banner().value(), lower(p.kind()), p.item().value(), p.rarity(), p.featured(),
                    lower(p.pityTriggered()), p.outcome() == null ? null : p.outcome().toLowerCase(Locale.ROOT), p.at());
        }
    }

    record ShopPurchase(@JsonProperty("purchase_id") UUID id, String shop, int version, String offer, int quantity, Line got, Line price, Instant at) {
        static ShopPurchase of(org.opengacha.shop.PurchaseSummary p) {
            return new ShopPurchase(p.purchaseId(), p.shopId(), p.version(), p.offerId(), p.quantity(), new Line(p.currency(), p.item(), p.amount()),
                    new Line(p.priceCurrency(), null, p.priceAmount()), p.at());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record StorePurchase(@JsonProperty("purchase_id") UUID id, String platform, @JsonProperty("transaction_id") String transactionId, String product,
            int quantity, @JsonProperty("price_minor") @Nullable Long priceMinor, @JsonProperty("price_currency") @Nullable String priceCurrency,
            boolean sandbox, @JsonProperty("credited_at") Instant creditedAt, @JsonProperty("refunded_at") @Nullable Instant refundedAt) {
        static StorePurchase of(org.opengacha.payments.PurchaseSummary p) {
            return new StorePurchase(p.purchaseId(), lower(p.platform()), p.storeTransactionId(), p.productId(), p.quantity(),
                    p.price() == null ? null : p.price().minorUnits(), p.price() == null ? null : p.price().currency().getCurrencyCode(), p.sandbox(),
                    p.creditedAt(), p.refundedAt());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Mail(@JsonProperty("mail_id") String id, String title, String body, List<Line> attachments, @JsonProperty("sent_at") Instant sentAt,
            @JsonProperty("expires_at") @Nullable Instant expiresAt, @JsonProperty("claimed_at") @Nullable Instant claimedAt) {
        static Mail of(MailView m) {
            return new Mail(m.id(), m.title(), m.body(), Line.of(m.attachments()), m.sentAt(), m.expiresAt(), m.claimedAt());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Drop(@JsonProperty("drop_id") UUID id, String type, String state, List<Line> contents, @JsonProperty("opened_at") Instant openedAt,
            @JsonProperty("closed_at") @Nullable Instant closedAt) {
        static Drop of(DropView d) {
            return new Drop(d.id(), d.type(), lower(d.state()), Line.of(d.contents()), d.openedAt(), d.closedAt());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Change(String field, @JsonProperty("old") @Nullable String oldValue, @JsonProperty("new") @Nullable String newValue, String reason,
            @JsonProperty("changed_by") String changedBy, Instant at) {
        static Change of(AccountChange c) {
            return new Change(c.field(), c.oldValue(), c.newValue(), c.reason(), c.changedBy(), c.changedAt());
        }
    }

    /** Only what is given changes. */
    record AccountUpdate(@JsonProperty("account_class") @Nullable String accountClass, @Nullable String jurisdiction,
            @JsonProperty("age_status") @Nullable String ageStatus, @JsonProperty("guardian_consent") @Nullable Boolean guardianConsent,
            @Nullable Boolean disabled, @Nullable Boolean flagged, @Nullable String reason) {}

    /**
     * @param sourceRef names this request; repeating it with the same one does nothing more. Not needed for a proposal
     * @param propose asks for a second admin's approval instead of granting
     */
    record GrantBody(@JsonProperty("source_ref") @Nullable String sourceRef, @Nullable List<Line> items, @Nullable String reason,
            @JsonProperty("ticket_ref") @Nullable String ticketRef, @Nullable Boolean propose) {}

    record MailBody(@JsonProperty("source_ref") @Nullable String sourceRef, @Nullable String title, @Nullable String body, @Nullable List<Line> items,
            @JsonProperty("expires_at") @Nullable Instant expiresAt, @Nullable String reason, @JsonProperty("ticket_ref") @Nullable String ticketRef,
            @Nullable Boolean propose) {}

    /** What came of it: a grant, a mail, or a proposal. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record GrantResult(@JsonProperty("grant_id") @Nullable Long grantId, @JsonProperty("mail_id") @Nullable UUID mailId,
            @JsonProperty("proposal_id") @Nullable UUID proposalId, boolean replayed) {}

    record ProposalsResponse(List<ProposalInfo> proposals) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ProposalInfo(@JsonProperty("proposal_id") UUID id, @JsonProperty("player_id") String player, String kind, List<Line> items,
            @Nullable String title, @Nullable String body, @JsonProperty("expires_at") @Nullable Instant expiresAt, @Nullable String reason,
            @JsonProperty("ticket_ref") @Nullable String ticketRef, String state, @JsonProperty("proposed_by") String proposedBy,
            @JsonProperty("proposed_at") Instant proposedAt, @JsonProperty("decided_by") @Nullable String decidedBy,
            @JsonProperty("decided_at") @Nullable Instant decidedAt, @JsonProperty("decision_reason") @Nullable String decisionReason) {
        static ProposalInfo of(Proposal p) {
            return new ProposalInfo(p.id(), String.valueOf(p.player().value()), p.mail() ? "mail" : "grant", Line.of(p.lines()), p.title(), p.body(),
                    p.expiresAt(), p.reason(), p.ticketRef(), lower(p.state()), p.proposedBy(), p.proposedAt(), p.decidedBy(), p.decidedAt(),
                    p.decisionReason());
        }
    }

    // ---------------------------------------------------------------- events

    record EventsResponse(List<Map<String, Object>> events) {}

    record SinksResponse(List<Sink> sinks) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Sink(String sink, long waiting, @JsonProperty("oldest_waiting") @Nullable Instant oldestWaiting, int failures,
            @JsonProperty("next_attempt_at") @Nullable Instant nextAttempt, @JsonProperty("last_error") @Nullable String lastError) {
        static Sink of(EventLog.SinkStatus s) {
            return new Sink(s.sink(), s.waiting(), s.oldestWaiting(), s.failures(), s.nextAttempt(), s.lastError());
        }
    }

    record RatesResponse(List<Rate> rates) {}

    /** @param deviation in standard deviations; null if something happened that the odds rule out */
    record Rate(@JsonProperty("rate_table") String table, int rarity, long pulls, long hits, double expected, @Nullable Double deviation) {
        static Rate of(org.opengacha.admin.RateMonitor.Line line) {
            return new Rate(line.table().toString(), line.rarity(), line.pulls(), line.hits(), line.expected(),
                    Double.isInfinite(line.deviation()) ? null : line.deviation());
        }
    }
}
