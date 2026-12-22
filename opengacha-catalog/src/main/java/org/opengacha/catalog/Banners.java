package org.opengacha.catalog;

import static org.opengacha.persistence.jooq.Tables.BANNER;
import static org.opengacha.persistence.jooq.Tables.BANNER_RATE_BINDING;
import static org.opengacha.persistence.jooq.Tables.BANNER_REGION;
import static org.opengacha.persistence.jooq.Tables.BANNER_REGION_CHANGE;
import static org.opengacha.persistence.jooq.Tables.BANNER_TYPE;
import static org.opengacha.persistence.jooq.Tables.BANNER_TYPE_COST;
import static org.opengacha.persistence.jooq.Tables.BANNER_TYPE_PRICING;
import static org.opengacha.persistence.jooq.Tables.RATE_TABLE_VERSION;
import static org.opengacha.persistence.jooq.Tables.REGION;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.HashMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.BannerTypeId;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.id.Tag;
import org.opengacha.config.BannerDef;
import org.opengacha.config.BannerTypeDef;
import org.opengacha.config.PityChange;
import org.opengacha.config.PityDiff;
import org.opengacha.config.VersionRef;
import org.opengacha.config.disclosure.Disclosure;
import org.opengacha.config.disclosure.DisclosureRenderer;
import org.opengacha.engine.event.BannerContext;
import org.opengacha.engine.event.Funding;
import org.opengacha.simulator.StateLimitException;
import org.opengacha.persistence.jooq.tables.records.BannerRateBindingRecord;
import org.opengacha.persistence.jooq.tables.records.BannerRecord;
import org.opengacha.persistence.jooq.tables.records.BannerRegionRecord;
import org.opengacha.persistence.jooq.tables.records.BannerTypeRecord;
import org.opengacha.persistence.jooq.tables.records.RegionRecord;

/**
 * Banners after import: approval and publish (design §9.1), then per-region schedule changes, the
 * kill switch (§9.4) and rate bindings (§9.2), and the view the pull transaction reads.
 *
 * <p>Publishing resolves the definition in every region: overlays apply, local times become
 * instants in the region's timezone, and each region gets a first rate binding with its odds
 * disclosure. From then on the definition is frozen; what can change is the schedule (before it
 * has passed), the kill switch, and the binding, each with a reason and a log entry.
 */
public final class Banners {

    private static final String PUBLISHED_REASON = "published";

    private final Clock clock;
    private final RateTableVersions versions;
    private final List<Funding> disclosureFunding;
    private final Disclosure.Options disclosureOptions;

    /**
     * @param disclosureFunding how a typical pull is paid for when computing the disclosure; reward
     *     rules that depend on funding (and their extra rolls) are disclosed for this case
     */
    public Banners(Clock clock, RateTableVersions versions, List<Funding> disclosureFunding) {
        this(clock, versions, disclosureFunding, Disclosure.Options.DEFAULT);
    }

    /** @param disclosureOptions the state limit for exact rates and the size of simulations */
    public Banners(Clock clock, RateTableVersions versions, List<Funding> disclosureFunding, Disclosure.Options disclosureOptions) {
        this.clock = clock;
        this.versions = versions;
        this.disclosureFunding = List.copyOf(disclosureFunding);
        this.disclosureOptions = Objects.requireNonNull(disclosureOptions, "disclosureOptions");
    }

    public VersionState state(DSLContext dsl, BannerId banner) {
        return VersionState.valueOf(banner(dsl, banner).getState());
    }

    public void approve(DSLContext dsl, BannerId id, Actor approver) {
        BannerRecord row = banner(dsl, id);
        requireState(row, VersionState.DRAFT, "approved");
        if (row.getAuthoredBy().equals(approver.id())) {
            throw Db.forbidden("banner " + id + " was authored by " + approver + ", who cannot also approve it");
        }
        resolve(dsl, row); // fails early if it could not be published
        row.setState(VersionState.APPROVED.name());
        row.setApprovedBy(approver.id());
        row.setApprovedAt(Db.now(clock));
        row.store();
        Db.changed(dsl, clock, "banner", id, row.getState(), approver);
    }

    public void reject(DSLContext dsl, BannerId id, Actor actor) {
        BannerRecord row = banner(dsl, id);
        requireState(row, VersionState.APPROVED, "rejected");
        row.setState(VersionState.DRAFT.name());
        row.setApprovedBy(null);
        row.setApprovedAt(null);
        row.store();
        Db.changed(dsl, clock, "banner", id, row.getState(), actor);
    }

    /**
     * Publishes an approved banner in every region. Each region gets its effective schedule and a
     * first rate binding, effective now, with the odds disclosure; regions an overlay disables
     * get a disabled entry.
     */
    public void publish(DSLContext dsl, BannerId id, Actor publisher) {
        BannerRecord row = banner(dsl, id);
        requireState(row, VersionState.APPROVED, "published");
        List<Resolved> regions = resolve(dsl, row);
        OffsetDateTime now = Db.now(clock);
        row.setState(VersionState.PUBLISHED.name());
        row.setPublishedBy(publisher.id());
        row.setPublishedAt(now);
        row.store();
        Db.changed(dsl, clock, "banner", id, row.getState(), publisher);
        Set<Tag> tags = tags(dsl, row);
        // the disclosure depends on the banner and the rate table version, not the region: build it once per version
        Map<VersionRef, Disclosure> disclosures = new HashMap<>();
        for (Resolved region : regions) {
            dsl.insertInto(BANNER_REGION)
                    .set(BANNER_REGION.BANNER_ID, id.value())
                    .set(BANNER_REGION.REGION_ID, (short) region.region().value())
                    .set(BANNER_REGION.ENABLED, region.enabled())
                    .set(BANNER_REGION.STARTS_AT, Db.at(region.start()))
                    .set(BANNER_REGION.ENDS_AT, Db.at(region.end()))
                    .set(BANNER_REGION.PAUSED, false)
                    .set(BANNER_REGION.UPDATED_AT, now)
                    .set(BANNER_REGION.UPDATED_BY, publisher.id())
                    .execute();
            insertBinding(dsl, id, tags, region.region(), region.rateTable(), now, PUBLISHED_REASON,
                    row.getAuthoredBy(), row.getApprovedBy(), null, null, disclosures);
        }
    }

    /**
     * Moves the start or end of a published banner in one region. A start can only move while the
     * banner has not started there, and an end while it has not ended; neither can move into the
     * past.
     */
    public void reschedule(DSLContext dsl, BannerId id, RegionId region, @Nullable Instant start, @Nullable Instant end,
            Actor actor, String reason) {
        String why = Db.requireReason(reason, "a schedule change");
        BannerRegionRecord row = region(dsl, id, region);
        Instant now = clock.instant();
        Instant oldStart = row.getStartsAt().toInstant();
        Instant oldEnd = row.getEndsAt().toInstant();
        List<String> changes = new ArrayList<>();
        if (start != null && !start.equals(oldStart)) {
            if (!now.isBefore(oldStart)) {
                throw Db.conflict("banner " + id + " already started in region " + region + " at " + oldStart);
            }
            if (!start.isAfter(now)) {
                throw invalid("start", "the new start " + start + " is not in the future");
            }
            changes.add("start " + oldStart + " -> " + start);
        }
        if (end != null && !end.equals(oldEnd)) {
            if (!now.isBefore(oldEnd)) {
                throw Db.conflict("banner " + id + " already ended in region " + region + " at " + oldEnd);
            }
            if (!end.isAfter(now)) {
                throw invalid("end", "the new end " + end + " is not in the future");
            }
            changes.add("end " + oldEnd + " -> " + end);
        }
        Instant newStart = start == null ? oldStart : start;
        Instant newEnd = end == null ? oldEnd : end;
        if (!newStart.isBefore(newEnd)) {
            throw invalid("end", "the banner would end (" + newEnd + ") before it starts (" + newStart + ")");
        }
        if (changes.isEmpty()) {
            return;
        }
        row.setStartsAt(Db.at(newStart));
        row.setEndsAt(Db.at(newEnd));
        row.setUpdatedAt(Db.at(now));
        row.setUpdatedBy(actor.id());
        row.store();
        log(dsl, id, region, String.join("; ", changes), why, actor);
    }

    /** The kill switch (design §9.4): stops pulls in one region without touching the rates. */
    public void pause(DSLContext dsl, BannerId id, RegionId region, Actor actor, String reason) {
        String why = Db.requireReason(reason, "pausing a banner");
        BannerRegionRecord row = region(dsl, id, region);
        if (row.getPaused()) {
            throw Db.conflict("banner " + id + " is already paused in region " + region);
        }
        row.setPaused(true);
        row.setPauseReason(why);
        row.setUpdatedAt(Db.now(clock));
        row.setUpdatedBy(actor.id());
        row.store();
        log(dsl, id, region, "paused", why, actor);
    }

    public void resume(DSLContext dsl, BannerId id, RegionId region, Actor actor, String reason) {
        String why = Db.requireReason(reason, "resuming a banner");
        BannerRegionRecord row = region(dsl, id, region);
        if (!row.getPaused()) {
            throw Db.conflict("banner " + id + " is not paused in region " + region);
        }
        row.setPaused(false);
        row.setPauseReason(null);
        row.setUpdatedAt(Db.now(clock));
        row.setUpdatedBy(actor.id());
        row.store();
        log(dsl, id, region, "resumed", why, actor);
    }

    /**
     * Binds a published banner in one region to another published rate table version, from
     * {@code effectiveFrom} on (never retroactive; null for now). Needs a reason and a second
     * person. The change is compared with the binding it replaces: if it is unfavourable to
     * players it also needs a {@code confirmation}. Reverting is binding the old version again.
     *
     * @return the new binding's ID
     */
    public long rebind(DSLContext dsl, BannerId id, RegionId region, VersionRef table, @Nullable Instant effectiveFrom,
            Actor requestedBy, Actor approvedBy, String reason, @Nullable String confirmation) {
        String why = Db.requireReason(reason, "a rate change");
        BannerRecord banner = banner(dsl, id);
        if (requestedBy.equals(approvedBy)) {
            throw Db.forbidden("a rate change needs a second person: " + requestedBy + " cannot approve their own request");
        }
        Instant from = effectiveFrom == null ? clock.instant() : effectiveFrom;
        PityDiff diff = compare(dsl, banner, id, region, table, effectiveFrom, from);
        if (diff != null && diff.requiresConfirmation() && (confirmation == null || confirmation.isBlank())) {
            throw Db.conflict("binding banner " + id + " to " + table + " is unfavourable to players and needs a confirmation",
                    diff.unfavourable().stream().map(PityChange::toString).toList());
        }
        long bindingId = insertBinding(dsl, id, tags(dsl, banner), region, table, Db.at(from), why,
                requestedBy.id(), approvedBy.id(), diff, confirmation, new HashMap<>());
        Events.of(clock, "banner_rates_bound").audit(requestedBy).region(region).ref(id).with("binding_id", bindingId).with("rate_table", table)
                .with("effective_from", from).with("approved_by", approvedBy).with("reason", why).record(dsl);
        return bindingId;
    }

    /**
     * What would get worse for players if the banner were bound to {@code table}; empty if nothing.
     * Fails like {@link #rebind} if the change is not possible.
     */
    public List<String> unfavourable(DSLContext dsl, BannerId id, RegionId region, VersionRef table, @Nullable Instant effectiveFrom) {
        PityDiff diff = compare(dsl, banner(dsl, id), id, region, table, effectiveFrom, effectiveFrom == null ? clock.instant() : effectiveFrom);
        return diff == null || !diff.requiresConfirmation() ? List.of() : diff.unfavourable().stream().map(PityChange::toString).toList();
    }

    /** Checks that the banner can use the table, and compares it with the one it replaces, if any. */
    private @Nullable PityDiff compare(DSLContext dsl, BannerRecord banner, BannerId id, RegionId region, VersionRef table,
            @Nullable Instant requested, Instant from) {
        region(dsl, id, region);
        if (requested != null && requested.isBefore(clock.instant())) {
            throw invalid("effective_from", "a binding cannot take effect in the past (" + requested + ")");
        }
        PityPoolId pool = typePool(dsl, banner);
        PublishedTable next = versions.published(dsl, table);
        if (!next.table().table().pityPool().equals(pool)) {
            throw Db.conflict("rate table " + table + " uses pity pool " + next.table().table().pityPool()
                    + ", but banner " + id + " uses " + pool);
        }
        BannerRateBindingRecord current = binding(dsl, id, region, from);
        return current == null ? null : PityDiff.compare(versions.published(dsl,
                new VersionRef(current.getRateTableId(), current.getRateTableVersion())).table().table(), next.table().table());
    }

    /** The banner as region {@code region} sees it at {@code at}; empty if not published there, or no rates yet. */
    public Optional<BannerView> view(DSLContext dsl, BannerId id, RegionId region, Instant at) {
        BannerRegionRecord regionRow = dsl.selectFrom(BANNER_REGION)
                .where(BANNER_REGION.BANNER_ID.eq(id.value()), BANNER_REGION.REGION_ID.eq((short) region.value()))
                .fetchOne();
        if (regionRow == null) {
            return Optional.empty();
        }
        BannerRateBindingRecord binding = binding(dsl, id, region, at);
        if (binding == null) {
            return Optional.empty();
        }
        BannerRecord banner = banner(dsl, id);
        Instant start = regionRow.getStartsAt().toInstant();
        Instant end = regionRow.getEndsAt().toInstant();
        BannerStatus status = !regionRow.getEnabled() ? BannerStatus.DISABLED
                : at.isBefore(start) ? BannerStatus.SCHEDULED
                : at.isBefore(end) ? BannerStatus.LIVE
                : BannerStatus.ENDED;
        PublishedTable rates = versions.published(dsl,
                new VersionRef(binding.getRateTableId(), binding.getRateTableVersion()));
        return Optional.of(new BannerView(id, new BannerTypeId(banner.getBannerTypeId()), typePool(dsl, banner),
                tags(dsl, banner), region, status, regionRow.getPaused(), start, end, binding.getBindingId(), rates));
    }

    /**
     * Banners a region can see at {@code at}: published there, enabled, and not yet ended, in
     * start order. Scheduled ones are included so clients can announce them; check
     * {@link BannerView#available()} before pulling.
     */
    public List<BannerView> list(DSLContext dsl, RegionId region, Instant at) {
        List<String> ids = dsl.select(BANNER_REGION.BANNER_ID)
                .from(BANNER_REGION)
                .where(BANNER_REGION.REGION_ID.eq((short) region.value()),
                        BANNER_REGION.ENABLED.isTrue(),
                        BANNER_REGION.ENDS_AT.gt(Db.at(at)))
                .orderBy(BANNER_REGION.STARTS_AT, BANNER_REGION.BANNER_ID)
                .fetch(BANNER_REGION.BANNER_ID);
        List<BannerView> views = new ArrayList<>();
        for (String id : ids) {
            view(dsl, new BannerId(id), region, at).ifPresent(views::add);
        }
        return views;
    }

    /** What pulling on a banner type costs; empty if it has no pricing. */
    public Optional<PullPricing> pricing(DSLContext dsl, BannerTypeId type) {
        Integer[] counts = dsl.select(BANNER_TYPE_PRICING.PULL_COUNTS).from(BANNER_TYPE_PRICING)
                .where(BANNER_TYPE_PRICING.BANNER_TYPE_ID.eq(type.value()))
                .fetchOne(BANNER_TYPE_PRICING.PULL_COUNTS);
        if (counts == null) {
            return Optional.empty();
        }
        List<BannerTypeDef.PullCost> cost = dsl.selectFrom(BANNER_TYPE_COST)
                .where(BANNER_TYPE_COST.BANNER_TYPE_ID.eq(type.value()))
                .orderBy(BANNER_TYPE_COST.POSITION)
                .fetch(row -> new BannerTypeDef.PullCost(new CurrencyId(row.getCurrencyId()), row.getAmount()));
        return Optional.of(new PullPricing(cost, List.of(counts)));
    }

    /** Every disclosure a region was shown for the banner, oldest first, with their date ranges. */
    public List<DisclosureRecord> disclosures(DSLContext dsl, BannerId id, RegionId region) {
        List<BannerRateBindingRecord> rows = dsl.selectFrom(BANNER_RATE_BINDING)
                .where(BANNER_RATE_BINDING.BANNER_ID.eq(id.value()), BANNER_RATE_BINDING.REGION_ID.eq((short) region.value()))
                .orderBy(BANNER_RATE_BINDING.EFFECTIVE_FROM, BANNER_RATE_BINDING.BINDING_ID)
                .fetch();
        List<DisclosureRecord> result = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            BannerRateBindingRecord row = rows.get(i);
            Instant until = i + 1 < rows.size() ? rows.get(i + 1).getEffectiveFrom().toInstant() : null;
            result.add(disclosure(dsl, row, until));
        }
        return result;
    }

    /** The disclosure in effect at {@code at}. */
    public Optional<DisclosureRecord> disclosure(DSLContext dsl, BannerId id, RegionId region, Instant at) {
        BannerRateBindingRecord row = binding(dsl, id, region, at);
        if (row == null) {
            return Optional.empty();
        }
        OffsetDateTime next = dsl.select(BANNER_RATE_BINDING.EFFECTIVE_FROM)
                .from(BANNER_RATE_BINDING)
                .where(BANNER_RATE_BINDING.BANNER_ID.eq(id.value()), BANNER_RATE_BINDING.REGION_ID.eq((short) region.value()),
                        BANNER_RATE_BINDING.EFFECTIVE_FROM.gt(Db.at(at)))
                .orderBy(BANNER_RATE_BINDING.EFFECTIVE_FROM)
                .limit(1)
                .fetchOne(BANNER_RATE_BINDING.EFFECTIVE_FROM);
        return Optional.of(disclosure(dsl, row, next == null ? null : next.toInstant()));
    }

    // ---------------------------------------------------------------- internals

    private record Resolved(RegionId region, boolean enabled, Instant start, Instant end, VersionRef rateTable) {}

    /** The definition in every region, checked; refuses if it could not be published as it is. */
    private List<Resolved> resolve(DSLContext dsl, BannerRecord row) {
        BannerDef def = BannerRows.definition(dsl, row);
        PityPoolId pool = typePool(dsl, row);
        List<RegionRecord> regions = dsl.selectFrom(REGION).orderBy(REGION.REGION_ID).fetch();
        List<String> problems = new ArrayList<>();
        Set<String> codes = new TreeSet<>();
        regions.forEach(region -> codes.add(region.getCode()));
        for (String code : def.overlays().keySet()) {
            if (!codes.contains(code)) {
                problems.add("overlay for unknown region '" + code + "'");
            }
        }
        if (regions.isEmpty()) {
            problems.add("there are no regions");
        }
        List<Resolved> result = new ArrayList<>();
        for (RegionRecord region : regions) {
            BannerDef.Effective effective = def.in(region.getCode());
            ZoneId zone = ZoneId.of(region.getTimezone());
            Instant start = effective.start().in(zone);
            Instant end = effective.end().in(zone);
            String where = "region " + region.getCode();
            if (!start.isBefore(end)) {
                problems.add(where + ": ends (" + end + ") at or before it starts (" + start + ")");
            }
            String state = dsl.select(RATE_TABLE_VERSION.STATE).from(RATE_TABLE_VERSION)
                    .where(RATE_TABLE_VERSION.RATE_TABLE_ID.eq(effective.rateTable().id()),
                            RATE_TABLE_VERSION.VERSION.eq(effective.rateTable().version()))
                    .fetchOne(RATE_TABLE_VERSION.STATE);
            if (state == null) {
                problems.add(where + ": rate table " + effective.rateTable() + " does not exist");
            } else if (!state.equals(VersionState.PUBLISHED.name())) {
                problems.add(where + ": rate table " + effective.rateTable() + " is " + state + ", not published");
            } else {
                PityPoolId tablePool = versions.published(dsl, effective.rateTable()).table().table().pityPool();
                if (!tablePool.equals(pool)) {
                    problems.add(where + ": rate table " + effective.rateTable() + " uses pity pool " + tablePool
                            + ", but the banner type uses " + pool);
                }
            }
            result.add(new Resolved(new RegionId(region.getRegionId()), effective.enabled(), start, end, effective.rateTable()));
        }
        if (!problems.isEmpty()) {
            throw Db.conflict("banner " + row.getBannerId() + " cannot be published", problems);
        }
        return result;
    }

    private long insertBinding(DSLContext dsl, BannerId id, Set<Tag> tags, RegionId region, VersionRef table,
            OffsetDateTime effectiveFrom, String reason, String requestedBy, String approvedBy,
            @Nullable PityDiff diff, @Nullable String confirmation, Map<VersionRef, Disclosure> disclosures) {
        Disclosure disclosure = disclosures.computeIfAbsent(table, ref -> {
            PublishedTable rates = versions.published(dsl, ref);
            try {
                return Disclosure.of(rates.table(), new BannerContext(id, tags), rates.catalog(), disclosureFunding, disclosureOptions);
            } catch (StateLimitException e) {
                throw Db.conflict("the odds of banner " + id + " cannot be computed exactly", List.of(e.getMessage()));
            }
        });
        return dsl.insertInto(BANNER_RATE_BINDING)
                .set(BANNER_RATE_BINDING.BANNER_ID, id.value())
                .set(BANNER_RATE_BINDING.REGION_ID, (short) region.value())
                .set(BANNER_RATE_BINDING.RATE_TABLE_ID, table.id())
                .set(BANNER_RATE_BINDING.RATE_TABLE_VERSION, table.version())
                .set(BANNER_RATE_BINDING.EFFECTIVE_FROM, effectiveFrom)
                .set(BANNER_RATE_BINDING.REASON, reason)
                .set(BANNER_RATE_BINDING.REQUESTED_BY, requestedBy)
                .set(BANNER_RATE_BINDING.APPROVED_BY, approvedBy)
                .set(BANNER_RATE_BINDING.CREATED_AT, Db.now(clock))
                .set(BANNER_RATE_BINDING.PITY_DIFF, diff == null ? null : RateTableVersions.text(diff))
                .set(BANNER_RATE_BINDING.CONFIRMATION, confirmation == null || confirmation.isBlank() ? null : confirmation.strip())
                .set(BANNER_RATE_BINDING.DISCLOSURE_JSON, DisclosureRenderer.json(disclosure))
                .set(BANNER_RATE_BINDING.DISCLOSURE_MARKDOWN, DisclosureRenderer.markdown(disclosure))
                .returning(BANNER_RATE_BINDING.BINDING_ID)
                .fetchOne()
                .getBindingId();
    }

    /** The binding in effect at {@code at}: the latest that took effect by then. */
    private static @Nullable BannerRateBindingRecord binding(DSLContext dsl, BannerId id, RegionId region, Instant at) {
        return dsl.selectFrom(BANNER_RATE_BINDING)
                .where(BANNER_RATE_BINDING.BANNER_ID.eq(id.value()), BANNER_RATE_BINDING.REGION_ID.eq((short) region.value()),
                        BANNER_RATE_BINDING.EFFECTIVE_FROM.le(Db.at(at)))
                .orderBy(BANNER_RATE_BINDING.EFFECTIVE_FROM.desc(), BANNER_RATE_BINDING.BINDING_ID.desc())
                .limit(1)
                .fetchOne();
    }

    private DisclosureRecord disclosure(DSLContext dsl, BannerRateBindingRecord row, @Nullable Instant until) {
        VersionRef ref = new VersionRef(row.getRateTableId(), row.getRateTableVersion());
        return new DisclosureRecord(row.getBindingId(), ref, versions.published(dsl, ref).hash(),
                row.getEffectiveFrom().toInstant(), until, row.getDisclosureJson(), row.getDisclosureMarkdown());
    }

    private void log(DSLContext dsl, BannerId id, RegionId region, String change, String reason, Actor actor) {
        dsl.insertInto(BANNER_REGION_CHANGE)
                .set(BANNER_REGION_CHANGE.BANNER_ID, id.value())
                .set(BANNER_REGION_CHANGE.REGION_ID, (short) region.value())
                .set(BANNER_REGION_CHANGE.CHANGE, change)
                .set(BANNER_REGION_CHANGE.REASON, reason)
                .set(BANNER_REGION_CHANGE.CHANGED_BY, actor.id())
                .set(BANNER_REGION_CHANGE.CHANGED_AT, Db.now(clock))
                .execute();
        Events.of(clock, "banner_region_changed").audit(actor).region(region).ref(id).with("change", change).with("reason", reason).record(dsl);
    }

    private static Set<Tag> tags(DSLContext dsl, BannerRecord banner) {
        Set<Tag> tags = new java.util.HashSet<>(Db.set(banner.getTags(), Tag::new));
        tags.addAll(Db.set(type(dsl, banner).getTags(), Tag::new));
        return Set.copyOf(tags);
    }

    private static PityPoolId typePool(DSLContext dsl, BannerRecord banner) {
        return new PityPoolId(type(dsl, banner).getPityPoolId());
    }

    private static BannerTypeRecord type(DSLContext dsl, BannerRecord banner) {
        return dsl.selectFrom(BANNER_TYPE).where(BANNER_TYPE.BANNER_TYPE_ID.eq(banner.getBannerTypeId())).fetchSingle();
    }

    private static BannerRecord banner(DSLContext dsl, BannerId id) {
        BannerRecord row = dsl.selectFrom(BANNER).where(BANNER.BANNER_ID.eq(id.value())).fetchOne();
        if (row == null) {
            throw Db.notFound("banner", id);
        }
        return row;
    }

    private static BannerRegionRecord region(DSLContext dsl, BannerId id, RegionId region) {
        BannerRegionRecord row = dsl.selectFrom(BANNER_REGION)
                .where(BANNER_REGION.BANNER_ID.eq(id.value()), BANNER_REGION.REGION_ID.eq((short) region.value()))
                .fetchOne();
        if (row == null) {
            throw Db.notFound("published banner in region", id + "@" + region);
        }
        return row;
    }

    private static void requireState(BannerRecord row, VersionState state, String action) {
        if (!row.getState().equals(state.name())) {
            throw Db.conflict("banner " + row.getBannerId() + " is " + row.getState() + "; only a " + state
                    + " banner can be " + action);
        }
    }

    private static DomainException invalid(String field, String message) {
        return new DomainException(new DomainError.Validation(field, message));
    }
}
