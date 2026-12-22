package org.opengacha.server.shop;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.IdempotencyKey;
import org.opengacha.common.id.ItemId;
import org.opengacha.persistence.IdempotencyStore;
import org.opengacha.persistence.RequestHash;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.pricing.MoneyContext;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.pricing.PlayerTerms;
import org.opengacha.server.account.AuthenticatedPlayer;
import org.opengacha.server.pricing.MoneyContexts;
import org.opengacha.server.shop.ShopApi.BuyRequest;
import org.opengacha.server.shop.ShopApi.HistoryEntry;
import org.opengacha.server.shop.ShopApi.HistoryResponse;
import org.opengacha.server.shop.ShopApi.OfferResponse;
import org.opengacha.server.shop.ShopApi.PurchaseResponse;
import org.opengacha.server.shop.ShopApi.ShopResponse;
import org.opengacha.server.shop.ShopApi.ShopsResponse;
import org.opengacha.shop.OfferView;
import org.opengacha.shop.Shops;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** The player-facing exchange shops (design §8.5), in the player's own region. */
@RestController
class ShopController {

    static final int MAX_HISTORY = 500;

    private final TransactionRunner transactions;
    private final IdempotencyStore idempotency;
    private final Shops shops;
    private final PlayerPolicies policies;
    private final JsonMapper json;

    ShopController(TransactionRunner transactions, IdempotencyStore idempotency, Shops shops, PlayerPolicies policies,
            JsonMapper json) {
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.shops = shops;
        this.policies = policies;
        this.json = json;
    }

    /** Every shop in force with its offers, availability and the player's remaining limits. */
    @GetMapping("/shops")
    ShopsResponse shops() {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        MoneyContext money = MoneyContexts.current();
        PlayerTerms terms = transactions.inTransaction(dsl -> policies.terms(dsl, player.player(), money));
        List<OfferView> offers = transactions.inTransaction(dsl -> shops.offers(dsl, player.player()));
        Map<String, List<OfferView>> byShop = new LinkedHashMap<>();
        offers.forEach(offer -> byShop.computeIfAbsent(offer.shopId(), id -> new ArrayList<>()).add(offer));
        List<ShopResponse> result = new ArrayList<>();
        byShop.forEach((id, views) -> result.add(new ShopResponse(id, views.getFirst().version(),
                views.stream().map(view -> OfferResponse.of(view, terms)).toList())));
        return new ShopsResponse(result);
    }

    /**
     * Buys an offer. A retry with the same {@code idempotency_key} returns the first response
     * unchanged; the same key with another request is a {@code 409}.
     */
    @PostMapping(path = "/shops/{shopId}/buy", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> buy(@PathVariable String shopId, @RequestBody BuyRequest request) {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        if (request.offerId() == null || request.offerId().isBlank()) {
            throw new DomainException(new DomainError.Validation("offer_id", "is required"));
        }
        IdempotencyKey key = key(request.idempotencyKey());
        ItemId item = request.item() == null ? null : item(request.item());
        int quantity = request.quantity() == null ? 1 : request.quantity();
        String offerId = request.offerId();
        RequestHash hash = RequestHash.of("shop/buy\n" + shopId + "\n" + offerId + "\n" + item + "\n" + quantity);
        MoneyContext money = MoneyContexts.current();
        String body = transactions.inPlayerTransaction(player.player(), tx -> idempotency.execute(tx, key, hash,
                () -> json.writeValueAsString(PurchaseResponse.of(shops.buy(tx, shopId, offerId, item, quantity, money)))));
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body);
    }

    @GetMapping("/me/purchases")
    HistoryResponse history(@RequestParam(defaultValue = "100") int limit) {
        if (limit < 1 || limit > MAX_HISTORY) {
            throw new DomainException(new DomainError.Validation("limit", "must be between 1 and " + MAX_HISTORY));
        }
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return new HistoryResponse(transactions.inTransaction(dsl -> shops.history(dsl, player.player(), limit))
                .stream().map(HistoryEntry::of).toList());
    }

    private static IdempotencyKey key(String text) {
        try {
            return new IdempotencyKey(text);
        } catch (RuntimeException e) {
            throw new DomainException(new DomainError.Validation("idempotency_key", e.getMessage()));
        }
    }

    private static ItemId item(String text) {
        try {
            return new ItemId(text);
        } catch (RuntimeException e) {
            throw new DomainException(new DomainError.Validation("item", e.getMessage()));
        }
    }
}
