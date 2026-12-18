package org.opengacha.server.inventory;

import java.time.Instant;
import java.util.List;
import org.opengacha.inventory.Inventory;
import org.opengacha.inventory.OwnedItem;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.account.AuthenticatedPlayer;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** The player's own items: {@code GET /me/inventory}. */
@RestController
class InventoryController {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record InventoryResponse(List<ItemResponse> items) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record ItemResponse(String item, String category, int rarity, int copies, Instant firstAcquiredAt) {

        static ItemResponse of(OwnedItem owned) {
            return new ItemResponse(owned.item().value(), owned.category(), owned.rarity(), owned.copies(), owned.firstAcquiredAt());
        }
    }

    private final TransactionRunner transactions;
    private final Inventory inventory;

    InventoryController(TransactionRunner transactions, Inventory inventory) {
        this.transactions = transactions;
        this.inventory = inventory;
    }

    @GetMapping("/me/inventory")
    InventoryResponse items() {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return new InventoryResponse(transactions.inTransaction(dsl -> inventory.items(dsl, player.player()))
                .stream().map(ItemResponse::of).toList());
    }
}
