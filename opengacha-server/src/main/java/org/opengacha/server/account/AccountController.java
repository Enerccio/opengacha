package org.opengacha.server.account;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.opengacha.account.Account;
import org.opengacha.account.Accounts;
import org.opengacha.account.AgeStatus;
import org.opengacha.account.IdentityVerifiers;
import org.opengacha.account.IssuedSession;
import org.opengacha.account.LoginIdentity;
import org.opengacha.account.Sessions;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.RegionId;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.persistence.region.Region;
import org.opengacha.persistence.region.RegionStore;
import org.opengacha.rewards.Drops;
import org.opengacha.server.account.AccountApi.AccountResponse;
import org.opengacha.server.account.AccountApi.CreateAccountRequest;
import org.opengacha.server.account.AccountApi.DirectoryEntry;
import org.opengacha.server.account.AccountApi.DirectoryResponse;
import org.opengacha.server.account.AccountApi.LoginRequest;
import org.opengacha.server.account.AccountApi.SessionResponse;
import org.opengacha.server.account.AccountApi.UpdateAccountRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Accounts and sessions.
 *
 * <pre>
 * POST   /accounts            create an account in a region and log in       (open)
 * POST   /sessions            log in to the identity's account in a region   (open)
 * POST   /accounts/directory  the identity's accounts in every region        (open)
 * DELETE /sessions/current    log out
 * DELETE /sessions            log out everywhere
 * GET    /me                  the account
 * PATCH  /me                  change the display name or store country, declare the age once
 * </pre>
 */
@RestController
class AccountController {

    private static final Logger LOG = LoggerFactory.getLogger(AccountController.class);

    private final TransactionRunner transactions;
    private final Accounts accounts;
    private final Sessions sessions;
    private final IdentityVerifiers verifiers;
    private final RegionStore regions;
    private final Drops drops;

    AccountController(TransactionRunner transactions, Accounts accounts, Sessions sessions, IdentityVerifiers verifiers,
            RegionStore regions, Drops drops) {
        this.transactions = transactions;
        this.accounts = accounts;
        this.sessions = sessions;
        this.verifiers = verifiers;
        this.regions = regions;
        this.drops = drops;
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    SessionResponse create(@RequestBody CreateAccountRequest request) {
        LoginIdentity identity = verify(request.provider(), request.credential());
        Region region = region(request.region());
        Account account = transactions.inTransaction(dsl ->
                accounts.create(dsl, region.id(), identity, request.displayName(), request.jurisdiction()));
        IssuedSession issued = sessions.issue(account.id(), identity);
        return SessionResponse.of(issued, AccountResponse.of(account, region.code()));
    }

    @PostMapping("/sessions")
    SessionResponse login(@RequestBody LoginRequest request) {
        LoginIdentity identity = verify(request.provider(), request.credential());
        Region region = region(request.region());
        Account account = transactions.inTransaction(dsl -> accounts.findByIdentity(dsl, identity, region.id()))
                .orElseThrow(() -> new DomainException(new DomainError.NotFound("Account in region", region.code())));
        if (account.disabled()) {
            throw new DomainException(new DomainError.AccountDisabled());
        }
        recoverDrops(account);
        IssuedSession issued = sessions.issue(account.id(), identity);
        return SessionResponse.of(issued, AccountResponse.of(account, region.code()));
    }

    /** Delivers what a crash or a lost connection left behind. It must never keep a player from logging in. */
    private void recoverDrops(Account account) {
        try {
            transactions.inPlayerTransaction(account.id(), drops::recover);
        } catch (RuntimeException e) {
            LOG.warn("Drops of player {} could not be recovered at login; the sweeper will try again", account.id(), e);
        }
    }

    @PostMapping("/accounts/directory")
    DirectoryResponse directory(@RequestBody LoginRequest request) {
        LoginIdentity identity = verify(request.provider(), request.credential());
        Map<RegionId, String> codes = regionCodes();
        List<Account> found = transactions.inTransaction(dsl -> accounts.directory(dsl, identity));
        return new DirectoryResponse(found.stream()
                .map(account -> new DirectoryEntry(codes.get(account.region()), account.id().toString()))
                .toList());
    }

    @DeleteMapping("/sessions/current")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout() {
        sessions.revoke(current().token());
    }

    @DeleteMapping("/sessions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logoutEverywhere() {
        sessions.revokeAll(current().player());
    }

    @GetMapping("/me")
    AccountResponse me() {
        AuthenticatedPlayer player = current();
        Account account = transactions.inTransaction(dsl -> accounts.find(dsl, player.player()))
                .orElseThrow(() -> new DomainException(new DomainError.NotFound("Player", player.player().toString())));
        return response(account);
    }

    @PatchMapping("/me")
    AccountResponse update(@RequestBody UpdateAccountRequest request) {
        AuthenticatedPlayer player = current();
        AgeStatus age = request.ageStatus() == null ? null : ageStatus(request.ageStatus());
        Account account = transactions.inPlayerTransaction(player.player(), tx -> {
            Account updated = null;
            if (request.displayName() != null) {
                updated = accounts.rename(tx, request.displayName());
            }
            if (age != null) {
                updated = accounts.declareAge(tx, age);
            }
            if (request.storeCountry() != null) {
                updated = accounts.setStoreCountry(tx, request.storeCountry());
            }
            return updated != null ? updated : accounts.find(tx.dsl(), tx.playerId()).orElseThrow();
        });
        return response(account);
    }

    private AccountResponse response(Account account) {
        return AccountResponse.of(account, regionCodes().get(account.region()));
    }

    private LoginIdentity verify(@Nullable String provider, @Nullable String credential) {
        if (credential == null) {
            throw new DomainException(new DomainError.Validation("credential", "A credential is required"));
        }
        return verifiers.verify(provider, credential);
    }

    private Region region(@Nullable String code) {
        if (code == null) {
            throw new DomainException(new DomainError.Validation("region", "A region code is required"));
        }
        return transactions.inTransaction(regions::findAll).stream()
                .filter(region -> region.code().equals(code))
                .findFirst()
                .orElseThrow(() -> new DomainException(new DomainError.NotFound("Region", code)));
    }

    private Map<RegionId, String> regionCodes() {
        return transactions.inTransaction(regions::findAll).stream()
                .collect(Collectors.toMap(Region::id, Region::code, (a, b) -> a));
    }

    private static AgeStatus ageStatus(String value) {
        try {
            return AgeStatus.valueOf(value.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new DomainException(new DomainError.Validation("age_status", "must be MINOR or ADULT, got '" + value + "'"));
        }
    }

    private static AuthenticatedPlayer current() {
        return AuthenticatedPlayer.current();
    }
}
