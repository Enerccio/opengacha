package org.opengacha.server.admin;

import static org.opengacha.server.admin.AdminApi.constant;
import static org.opengacha.server.admin.AdminApi.invalid;
import static org.opengacha.server.admin.AdminApi.required;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.admin.CatalogOverview;
import org.opengacha.admin.RateChanges;
import org.opengacha.admin.VersionSummary;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.catalog.RateTableVersions;
import org.opengacha.catalog.ShopVersions;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.BannerId;
import org.opengacha.config.CampaignDef;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.InvalidConfigException;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.VersionRef;
import org.opengacha.config.VersionedDocument;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.persistence.region.Region;
import org.opengacha.persistence.region.RegionStore;
import org.opengacha.promo.PromoCodes;
import org.opengacha.rewards.Campaign;
import org.opengacha.rewards.Campaigns;
import org.opengacha.rewards.Mailbox;
import org.opengacha.server.admin.AdminApi.BannerAction;
import org.opengacha.server.admin.AdminApi.BannerRegion;
import org.opengacha.server.admin.AdminApi.BannerRegions;
import org.opengacha.server.admin.AdminApi.CampaignInfo;
import org.opengacha.server.admin.AdminApi.CampaignsResponse;
import org.opengacha.server.admin.AdminApi.CodesRequest;
import org.opengacha.server.admin.AdminApi.CodesResponse;
import org.opengacha.server.admin.AdminApi.ImportRequest;
import org.opengacha.server.admin.AdminApi.ImportResponse;
import org.opengacha.server.admin.AdminApi.RateChangeDecision;
import org.opengacha.server.admin.AdminApi.RateChangeInfo;
import org.opengacha.server.admin.AdminApi.RateChangeRequest;
import org.opengacha.server.admin.AdminApi.RateChangesResponse;
import org.opengacha.server.admin.AdminApi.Reason;
import org.opengacha.server.admin.AdminApi.Version;
import org.opengacha.server.admin.AdminApi.VersionAction;
import org.opengacha.server.admin.AdminApi.Versions;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The catalog's and the campaigns' lifecycle: import, approve, reject, publish, pause, cancel. */
@RestController
@RequestMapping("/admin")
class AdminCatalogController {

    /** What has versions. Banners have none; the other names are the documents of the configuration. */
    enum Kind { RATE_TABLE, BANNER, SHOP, PRICE_CATALOG, JURISDICTION_POLICIES, DROP_TYPES }

    enum Action { APPROVE, REJECT, PUBLISH }

    enum Decision { APPROVE, REJECT }

    enum BannerChange { PAUSE, RESUME, RESCHEDULE }

    enum CampaignAction { APPROVE, REJECT, PUBLISH, CANCEL }

    private final TransactionRunner transactions;
    private final CatalogOverview overview;
    private final CatalogImport importer;
    private final RateTableVersions tables;
    private final Banners banners;
    private final ShopVersions shops;
    private final CatalogDocuments documents;
    private final Campaigns campaigns;
    private final Mailbox mailbox;
    private final PromoCodes codes;
    private final RegionStore regions;
    private final RateChanges rateChanges;
    private final Clock clock;

    AdminCatalogController(TransactionRunner transactions, CatalogOverview overview, CatalogImport importer, RateTableVersions tables, Banners banners,
            ShopVersions shops, CatalogDocuments documents, Campaigns campaigns, Mailbox mailbox, PromoCodes codes, RegionStore regions,
            RateChanges rateChanges, Clock clock) {
        this.transactions = transactions;
        this.overview = overview;
        this.importer = importer;
        this.tables = tables;
        this.banners = banners;
        this.shops = shops;
        this.documents = documents;
        this.campaigns = campaigns;
        this.mailbox = mailbox;
        this.codes = codes;
        this.regions = regions;
        this.rateChanges = rateChanges;
        this.clock = clock;
    }

    /** Imports a whole bundle, as the console does: what it no longer has is deprecated. */
    @PostMapping("/catalog/import")
    ImportResponse importConfig(@RequestBody ImportRequest request) {
        Actor actor = AuthenticatedAdmin.current().actor();
        if (request.files() == null || request.files().isEmpty()) {
            throw invalid("files", "send every file of the bundle, each with a name and its content");
        }
        List<ConfigSource> sources = request.files().stream()
                .map(file -> new ConfigSource(required(file.name(), "files.name"), required(file.content(), "files.content"))).toList();
        LoadedConfig config;
        try {
            config = ConfigLoader.load(sources);
        } catch (InvalidConfigException e) {
            throw invalid("files", String.valueOf(e.getMessage()));
        }
        return ImportResponse.of(transactions.inTransaction(dsl -> importer.importConfig(dsl, config, actor)));
    }

    @GetMapping("/catalog/{kind}")
    Versions versions(@PathVariable String kind) {
        Kind of = constant(Kind.class, kind, "kind");
        return new Versions(transactions.inTransaction(dsl -> versions(dsl, of)).stream().map(Version::of).toList());
    }

    private List<VersionSummary> versions(DSLContext dsl, Kind kind) {
        return switch (kind) {
            case RATE_TABLE -> overview.rateTables(dsl);
            case BANNER -> overview.banners(dsl);
            case SHOP -> overview.shops(dsl);
            case PRICE_CATALOG, JURISDICTION_POLICIES, DROP_TYPES -> overview.documents(dsl, kind.name());
        };
    }

    /** Approves, rejects or publishes. {@code id} is for rate tables, banners and shops; {@code version} for all but banners. */
    @PostMapping("/catalog/{kind}/{action}")
    Version change(@PathVariable String kind, @PathVariable String action, @RequestBody VersionAction request) {
        Kind of = constant(Kind.class, kind, "kind");
        Action what = constant(Action.class, action, "action");
        Actor actor = AuthenticatedAdmin.current().actor();
        boolean named = of == Kind.RATE_TABLE || of == Kind.BANNER || of == Kind.SHOP;
        String id = named ? required(request.id(), "id") : of.name().toLowerCase(Locale.ROOT);
        int version = of == Kind.BANNER ? 0 : required(request.version(), "version");
        return transactions.inTransaction(dsl -> {
            switch (of) {
                case RATE_TABLE -> {
                    VersionRef ref = ref(id, version);
                    switch (what) {
                        case APPROVE -> tables.approve(dsl, ref, actor);
                        case REJECT -> tables.reject(dsl, ref, actor);
                        case PUBLISH -> tables.publish(dsl, ref, actor, request.confirmation());
                    }
                }
                case BANNER -> {
                    switch (what) {
                        case APPROVE -> banners.approve(dsl, banner(id), actor);
                        case REJECT -> banners.reject(dsl, banner(id), actor);
                        case PUBLISH -> banners.publish(dsl, banner(id), actor);
                    }
                }
                case SHOP -> {
                    VersionRef ref = ref(id, version);
                    switch (what) {
                        case APPROVE -> shops.approve(dsl, ref, actor);
                        case REJECT -> shops.reject(dsl, ref, actor);
                        case PUBLISH -> shops.publish(dsl, ref, actor);
                    }
                }
                case PRICE_CATALOG, JURISDICTION_POLICIES, DROP_TYPES -> {
                    VersionedDocument.Kind document = VersionedDocument.Kind.valueOf(of.name());
                    switch (what) {
                        case APPROVE -> documents.approve(dsl, document, version, actor);
                        case REJECT -> documents.reject(dsl, document, version, actor);
                        case PUBLISH -> documents.publish(dsl, document, version, actor);
                    }
                }
            }
            return versions(dsl, of).stream().filter(v -> v.version() == version && (!named || v.id().equals(id))).findFirst().map(Version::of)
                    .orElseThrow();
        });
    }

    @GetMapping("/banners/{id}/regions")
    BannerRegions bannerRegions(@PathVariable String id) {
        return transactions.inTransaction(dsl -> regions(dsl, banner(id)));
    }

    /** The kill switch, and moving a banner's start or end, in one region. */
    @PostMapping("/banners/{id}/{change}")
    BannerRegions change(@PathVariable String id, @PathVariable String change, @RequestBody BannerAction request) {
        BannerChange what = constant(BannerChange.class, change, "change");
        Actor actor = AuthenticatedAdmin.current().actor();
        BannerId banner = banner(id);
        String reason = required(request.reason(), "reason");
        return transactions.inTransaction(dsl -> {
            Region region = region(dsl, request.region());
            switch (what) {
                case PAUSE -> banners.pause(dsl, banner, region.id(), actor, reason);
                case RESUME -> banners.resume(dsl, banner, region.id(), actor, reason);
                case RESCHEDULE -> banners.reschedule(dsl, banner, region.id(), request.startsAt(), request.endsAt(), actor, reason);
            }
            return regions(dsl, banner);
        });
    }

    /** Asks for other rates on a published banner. A second person approves it, and it takes effect. */
    @PostMapping("/banners/{id}/rates")
    RateChangeInfo changeRates(@PathVariable String id, @RequestBody RateChangeRequest request) {
        Actor actor = AuthenticatedAdmin.current().actor();
        VersionRef table = ref(required(request.table(), "rate_table"), required(request.version(), "version"));
        String reason = required(request.reason(), "reason");
        return RateChangeInfo.of(transactions.inTransaction(dsl -> rateChanges.propose(dsl, banner(id), region(dsl, request.region()).id(), table,
                request.effectiveFrom(), reason, actor)));
    }

    /** The changes waiting for a decision, oldest first; with {@code all=true} every one, newest first. */
    @GetMapping("/rate-changes")
    RateChangesResponse rateChanges(@RequestParam(defaultValue = "false") boolean all, @RequestParam(defaultValue = "100") int limit) {
        int max = AdminPlayersController.limit(limit);
        return new RateChangesResponse(transactions.inTransaction(dsl -> all ? rateChanges.all(dsl, max) : rateChanges.open(dsl)).stream()
                .map(RateChangeInfo::of).toList());
    }

    @PostMapping("/rate-changes/{id}/{decision}")
    RateChangeInfo decide(@PathVariable UUID id, @PathVariable String decision, @RequestBody(required = false) @Nullable RateChangeDecision request) {
        Decision what = constant(Decision.class, decision, "decision");
        Actor actor = AuthenticatedAdmin.current().actor();
        return RateChangeInfo.of(transactions.inTransaction(dsl -> switch (what) {
            case APPROVE -> rateChanges.approve(dsl, id, actor, request == null ? null : request.confirmation());
            case REJECT -> rateChanges.reject(dsl, id, actor, request == null ? null : request.reason());
        }));
    }

    private Region region(DSLContext dsl, @Nullable String code) {
        return regions.findAll(dsl).stream().filter(r -> r.code().equals(code)).findFirst()
                .orElseThrow(() -> new DomainException(new DomainError.NotFound("Region", String.valueOf(code))));
    }

    private BannerRegions regions(DSLContext dsl, BannerId banner) {
        List<BannerRegion> found = new ArrayList<>();
        for (Region region : regions.findAll(dsl)) {
            banners.view(dsl, banner, region.id(), clock.instant()).ifPresent(view -> found.add(new BannerRegion(region.code(),
                    AdminApi.lower(view.status()), view.paused(), view.startsAt(), view.endsAt(), view.rates().ref().toString())));
        }
        return new BannerRegions(found);
    }

    // ---------------------------------------------------------------- campaigns

    @GetMapping("/campaigns/{kind}")
    CampaignsResponse campaigns(@PathVariable String kind) {
        CampaignDef.Kind of = constant(CampaignDef.Kind.class, kind, "kind");
        return new CampaignsResponse(transactions.inTransaction(dsl -> campaigns.all(dsl, of).stream().map(c -> info(dsl, c)).toList()));
    }

    @PostMapping("/campaigns/{kind}/{id}/{action}")
    CampaignInfo change(@PathVariable String kind, @PathVariable String id, @PathVariable String action, @RequestBody(required = false) @Nullable Reason request) {
        CampaignDef.Kind of = constant(CampaignDef.Kind.class, kind, "kind");
        CampaignAction what = constant(CampaignAction.class, action, "action");
        Actor actor = AuthenticatedAdmin.current().actor();
        return transactions.inTransaction(dsl -> {
            switch (what) {
                case APPROVE -> campaigns.approve(dsl, of, id, actor);
                case REJECT -> campaigns.reject(dsl, of, id, actor);
                case PUBLISH -> campaigns.publish(dsl, of, id, actor);
                case CANCEL -> campaigns.cancel(dsl, of, id, actor, request == null ? null : request.reason());
            }
            return info(dsl, campaigns.campaign(dsl, of, id));
        });
    }

    /** Makes single-use codes. They are in this answer only; the server keeps their hashes. */
    @PostMapping("/campaigns/promo_code/{id}/codes")
    CodesResponse generate(@PathVariable String id, @RequestBody CodesRequest request) {
        Actor actor = AuthenticatedAdmin.current().actor();
        int count = required(request.count(), "count");
        return new CodesResponse(transactions.inTransaction(dsl -> codes.generate(dsl, id, count, actor)));
    }

    private CampaignInfo info(DSLContext dsl, Campaign campaign) {
        return CampaignInfo.of(campaign, campaign.definition().kind() == CampaignDef.Kind.MAIL ? mailbox.claims(dsl, campaign.id())
                : codes.redemptions(dsl, campaign.id()));
    }

    private static VersionRef ref(String id, int version) {
        try {
            return new VersionRef(id, version);
        } catch (IllegalArgumentException e) {
            throw invalid("version", String.valueOf(e.getMessage()));
        }
    }

    private static BannerId banner(String id) {
        try {
            return new BannerId(id);
        } catch (IllegalArgumentException e) {
            throw invalid("id", "is not a banner ID");
        }
    }
}
