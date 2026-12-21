package org.opengacha.wallet;

import java.util.Set;

/**
 * How a debt behaves, fixed when it is made.
 *
 * @param coveredBy which currency pays it down as soon as it is credited; always includes paid
 * @param blocks what the player cannot do until it is covered
 */
public record DebtTerms(Set<LotKind> coveredBy, Set<DebtBlock> blocks) {

    public DebtTerms {
        coveredBy = Set.copyOf(coveredBy);
        blocks = Set.copyOf(blocks);
        if (!coveredBy.contains(LotKind.PAID)) {
            throw new IllegalArgumentException("Paid currency always covers a debt");
        }
    }
}
