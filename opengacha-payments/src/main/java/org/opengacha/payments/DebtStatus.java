package org.opengacha.payments;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.wallet.Debt;

/**
 * What a player should be told about their debts.
 *
 * @param graceEndsAt when the account is acted on if they are not covered; null for no deadline
 * @param endingSoon whether that is so close that the player should be warned again
 */
public record DebtStatus(List<Debt> debts, @Nullable Instant graceEndsAt, boolean endingSoon) {

    public DebtStatus {
        debts = List.copyOf(debts);
    }
}
