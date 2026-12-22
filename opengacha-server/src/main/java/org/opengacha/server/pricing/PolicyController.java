package org.opengacha.server.pricing;

import org.opengacha.account.Accounts;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.pricing.PlayerTerms;
import org.opengacha.server.account.AuthenticatedPlayer;
import org.opengacha.server.pricing.PricingApi.PolicyRequest;
import org.opengacha.server.pricing.PricingApi.PolicyResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the player's jurisdiction and their own choice allow (design §13.4).
 *
 * <pre>
 * GET   /me/policy   what applies now
 * PATCH /me/policy   {paid_random_rewards: false} switches pulls with paid currency off; true, on again
 * </pre>
 */
@RestController
class PolicyController {

    private final TransactionRunner transactions;
    private final PlayerPolicies policies;
    private final Accounts accounts;

    PolicyController(TransactionRunner transactions, PlayerPolicies policies, Accounts accounts) {
        this.transactions = transactions;
        this.policies = policies;
        this.accounts = accounts;
    }

    @GetMapping("/me/policy")
    PolicyResponse policy() {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        return PolicyResponse.of(transactions.inTransaction(dsl -> policies.terms(dsl, player.player(), MoneyContexts.current())));
    }

    @PatchMapping("/me/policy")
    PolicyResponse choose(@RequestBody PolicyRequest request) {
        AuthenticatedPlayer player = AuthenticatedPlayer.current();
        if (request.paidRandomRewards() == null) {
            throw new DomainException(new DomainError.Validation("paid_random_rewards", "is required"));
        }
        boolean optOut = !request.paidRandomRewards();
        return PolicyResponse.of(transactions.inPlayerTransaction(player.player(), tx -> {
            PlayerTerms terms = policies.terms(tx.dsl(), tx.playerId(), MoneyContexts.current());
            if (optOut && !terms.optedOut() && !terms.policy().optOut()) {
                throw new DomainException(new DomainError.Restricted("opt_out_paid_random_rewards", "This choice is not offered in your jurisdiction"));
            }
            accounts.optOutOfPaidRandom(tx, optOut);
            return policies.terms(tx.dsl(), tx.playerId(), MoneyContexts.current());
        }));
    }
}
