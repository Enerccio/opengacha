package org.opengacha.inventory;

import java.util.List;
import org.opengacha.common.id.ItemId;
import org.opengacha.wallet.GrantResult;

/**
 * The result of one {@link Inventory#acquire}.
 *
 * @param acquisitionId the row in the acquisition log; currency it granted carries the source
 *     reference {@code acquisition:<id>}
 * @param rulesId the acquisition rules applied
 * @param rulesVersion their version, for replay
 * @param grants currency granted for a duplicate or a converted copy
 */
public record ItemAcquired(
        long acquisitionId,
        ItemId item,
        AcquisitionOutcome outcome,
        int copiesBefore,
        int copiesAfter,
        String rulesId,
        int rulesVersion,
        List<GrantResult> grants) {

    public ItemAcquired {
        grants = List.copyOf(grants);
    }
}
