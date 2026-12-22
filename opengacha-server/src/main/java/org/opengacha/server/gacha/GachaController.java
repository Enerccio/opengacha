package org.opengacha.server.gacha;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.DisclosureRecord;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.IdempotencyKey;
import org.opengacha.common.id.ItemId;
import org.opengacha.engine.run.PityStates;
import org.opengacha.gacha.Gacha;
import org.opengacha.persistence.IdempotencyStore;
import org.opengacha.persistence.RequestHash;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.pricing.BannerCosts;
import org.opengacha.pricing.MoneyContext;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.pricing.PlayerTerms;
import org.opengacha.server.account.AuthenticatedPlayer;
import org.opengacha.server.gacha.GachaApi.BannerResponse;
import org.opengacha.server.gacha.GachaApi.BannersResponse;
import org.opengacha.server.gacha.GachaApi.HistoryEntry;
import org.opengacha.server.gacha.GachaApi.HistoryResponse;
import org.opengacha.server.gacha.GachaApi.PityResponse;
import org.opengacha.server.gacha.GachaApi.PoolResponse;
import org.opengacha.server.gacha.GachaApi.PullRequest;
import org.opengacha.server.gacha.GachaApi.PullResponse;
import org.opengacha.server.gacha.GachaApi.RateTableRef;
import org.opengacha.server.gacha.GachaApi.RatesResponse;
import org.opengacha.server.gacha.GachaApi.TargetRequest;
import org.opengacha.server.gacha.GachaApi.TargetResponse;
import org.opengacha.server.pricing.MoneyContexts;
import org.opengacha.server.pricing.PricingApi.Costs;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The player-facing gacha API: banners and their odds, pulling, pity and pull history (design
 * §7.5, §10). Every endpoint works in the player's own region.
 */
@RestController
class GachaController {

    static final int MAX_HISTORY = 500;

    private final TransactionRunner transactions;
    private final IdempotencyStore idempotency;
    private final Gacha gacha;
    private final Banners banners;
    private final PlayerPolicies policies;
    private final Clock clock;
    private final JsonMapper json;

    GachaController(TransactionRunner transactions, IdempotencyStore idempotency, Gacha gacha, Banners banners,
            PlayerPolicies policies, Clock clock, JsonMapper json) {
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.gacha = gacha;
        this.banners = banners;
        this.policies = policies;
        this.clock = clock;
        this.json = json;
    }

    /**
     * Pulls. A retry with the same {@code idempotency_key} returns the first response unchanged; the
     * same key with another request is a {@code 409}.
     */
    @PostMapping(path = "/gacha/pull", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> pull(@RequestBody PullRequest request) {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        if (request.bannerId() == null || request.bannerId().isBlank()) {
            throw new DomainException(new DomainError.Validation("banner_id", "is required"));
        }
        if (request.count() == null) {
            throw new DomainException(new DomainError.Validation("count", "is required"));
        }
        IdempotencyKey key = key(request.idempotencyKey());
        BannerId banner = banner(request.bannerId());
        int count = request.count();
        RequestHash hash = RequestHash.of("gacha/pull\n" + banner + "\n" + count);
        MoneyContext money = MoneyContexts.current();
        String body = transactions.inPlayerTransaction(player.player(), tx -> idempotency.execute(tx, key, hash,
                () -> json.writeValueAsString(PullResponse.of(gacha.pull(tx, banner, count, money)))));
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body);
    }

    @GetMapping("/banners")
    BannersResponse banners() {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return transactions.inTransaction(dsl -> {
            List<BannerResponse> result = new ArrayList<>();
            PlayerTerms terms = policies.terms(dsl, player.player(), MoneyContexts.current());
            for (var view : banners.list(dsl, player.player().region(), clock.instant())) {
                result.add(BannerResponse.of(view, banners.pricing(dsl, view.type()).orElse(null), terms));
            }
            return new BannersResponse(result);
        });
    }

    /** The odds disclosure in effect now in the player's region (design §7.5), and what the odds mean in money. */
    @GetMapping("/banners/{id}/rates")
    RatesResponse rates(@PathVariable String id) {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        BannerId banner = banner(id);
        return transactions.inTransaction(dsl -> {
            DisclosureRecord record = banners.disclosure(dsl, banner, player.player().region(), clock.instant())
                    .orElseThrow(() -> new DomainException(new DomainError.NotFound("banner", id)));
            JsonNode odds = json.readTree(record.json());
            PlayerTerms terms = policies.terms(dsl, player.player(), MoneyContexts.current());
            BannerCosts costs = terms.prices() == null || !terms.showsEstimates() ? null
                    : banners.view(dsl, banner, player.player().region(), clock.instant())
                            .flatMap(view -> banners.pricing(dsl, view.type()))
                            .map(pricing -> BannerCosts.of(odds, pricing.cost(), terms.prices())).orElse(null);
            return new RatesResponse(id, new RateTableRef(record.rateTable().id(), record.rateTable().version()),
                    record.contentHash(), record.from(), record.until(), odds, record.markdown(),
                    costs == null ? null : Costs.of(costs, terms));
        });
    }

    /** What the player may aim at on a banner, and what they do aim at. */
    @GetMapping("/banners/{id}/target")
    TargetResponse target(@PathVariable String id) {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return TargetResponse.of(transactions.inTransaction(dsl -> gacha.target(dsl, player.player(), banner(id))));
    }

    /** Aims at an item; choosing another one starts its points again at 0. */
    @PostMapping("/banners/{id}/target")
    TargetResponse chooseTarget(@PathVariable String id, @RequestBody TargetRequest request) {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        BannerId banner = banner(id);
        ItemId item;
        try {
            item = request.item() == null ? null : new ItemId(request.item());
        } catch (RuntimeException e) {
            throw new DomainException(new DomainError.Validation("item", "is not an item"));
        }
        return TargetResponse.of(transactions.inPlayerTransaction(player.player(), tx -> gacha.chooseTarget(tx, banner, item)));
    }

    @GetMapping("/me/pity")
    PityResponse pity() {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        PityStates states = transactions.inTransaction(dsl -> gacha.pity(dsl, player.player()));
        List<PoolResponse> pools = new ArrayList<>();
        states.pools().entrySet().stream()
                .sorted(java.util.Comparator.comparing(entry -> entry.getKey().value()))
                .forEach(entry -> {
                    Map<String, Integer> counters = new TreeMap<>();
                    entry.getValue().values().forEach((counter, value) -> counters.put(counter.value(), value));
                    pools.add(new PoolResponse(entry.getKey().value(), counters));
                });
        return new PityResponse(pools);
    }

    @GetMapping("/me/pulls")
    HistoryResponse history(@RequestParam(defaultValue = "100") int limit) {
        if (limit < 1 || limit > MAX_HISTORY) {
            throw new DomainException(new DomainError.Validation("limit", "must be between 1 and " + MAX_HISTORY));
        }
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return new HistoryResponse(transactions.inTransaction(dsl -> gacha.history(dsl, player.player(), limit))
                .stream().map(HistoryEntry::of).toList());
    }

    private static IdempotencyKey key(String text) {
        try {
            return new IdempotencyKey(text);
        } catch (RuntimeException e) {
            throw new DomainException(new DomainError.Validation("idempotency_key", e.getMessage()));
        }
    }

    private static BannerId banner(String text) {
        try {
            return new BannerId(text);
        } catch (RuntimeException e) {
            throw new DomainException(new DomainError.NotFound("banner", text));
        }
    }
}
