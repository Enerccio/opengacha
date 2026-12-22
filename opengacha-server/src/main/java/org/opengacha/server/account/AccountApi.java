package org.opengacha.server.account;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.account.Account;
import org.opengacha.account.IssuedSession;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Request and response bodies of the account API. Keys are snake_case. Player IDs are strings:
 * they use all 63 bits, more than a JavaScript number holds exactly.
 */
final class AccountApi {

    private AccountApi() {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record CreateAccountRequest(@Nullable String provider, @Nullable String credential, @Nullable String region,
            @Nullable String displayName, @Nullable String jurisdiction) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record LoginRequest(@Nullable String provider, @Nullable String credential, @Nullable String region) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record UpdateAccountRequest(@Nullable String displayName, @Nullable String ageStatus, @Nullable String storeCountry) {}

    /**
     * Account attributes a player may see. The account class is deliberately absent: an internal
     * account must look like any other in game (design §11.5).
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record AccountResponse(String playerId, String region, @Nullable String displayName, @Nullable String jurisdiction,
            @Nullable String storeCountry, String ageStatus, boolean guardianConsent, Instant createdAt) {

        static AccountResponse of(Account account, String regionCode) {
            return new AccountResponse(account.id().toString(), regionCode, account.displayName(), account.jurisdiction(),
                    account.storeCountry(), account.ageStatus().name(), account.guardianConsent(), account.createdAt());
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record SessionResponse(String token, Instant expiresAt, AccountResponse account) {

        static SessionResponse of(IssuedSession issued, AccountResponse account) {
            return new SessionResponse(issued.token(), issued.session().expiresAt(), account);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record DirectoryEntry(String region, String playerId) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record DirectoryResponse(List<DirectoryEntry> accounts) {}
}
