package org.opengacha.payments;

import java.util.List;

/** A product on sale in one store: its ID there, and what one purchase grants. */
public record ProductView(String productId, String storeProductId, List<CreditOutcome.Line> grants) {

    public ProductView {
        grants = List.copyOf(grants);
    }
}
