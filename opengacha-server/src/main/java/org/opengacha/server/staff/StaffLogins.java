package org.opengacha.server.staff;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.opengacha.admin.StaffUsers;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.persistence.TransactionRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** All the logins that are switched on. */
public final class StaffLogins {

    private static final Logger LOG = LoggerFactory.getLogger(StaffLogins.class);

    private final List<StaffLogin> logins;
    private final LoginAttempts attempts;
    private final TransactionRunner transactions;
    private final @Nullable StaffUsers users;

    StaffLogins(List<StaffLogin> logins, LoginAttempts attempts, TransactionRunner transactions, @Nullable StaffUsers users) {
        this.logins = List.copyOf(logins);
        this.attempts = attempts;
        this.transactions = transactions;
        this.users = users;
        Set<String> ids = new HashSet<>();
        for (StaffLogin login : logins) {
            if (!ids.add(login.id())) {
                throw new IllegalStateException("Two staff logins are called " + login.id());
            }
        }
        if (!logins.isEmpty()) {
            LOG.info("Staff can sign in with: {}", String.join(", ", logins.stream().map(StaffLogin::id).toList()));
        }
    }

    public boolean passwords() {
        return !of(StaffLogin.Password.class).isEmpty();
    }

    /** Whether no login is on but this one. */
    public boolean onlyLogin(Class<? extends StaffLogin> kind) {
        return logins.stream().allMatch(kind::isInstance);
    }

    public boolean tokens() {
        return !of(StaffLogin.Token.class).isEmpty();
    }

    public List<StaffLogin.Browser> browser() {
        return of(StaffLogin.Browser.class);
    }

    /** Users with a password in the database, if that login is on. */
    public Optional<StaffUsers> users() {
        return Optional.ofNullable(users);
    }

    /**
     * Signs somebody in with whichever login knows this name and password.
     *
     * @throws DomainException Unauthenticated, RateLimited after too many failures, or Unavailable if
     *     a login could not be asked and no other one let them in
     */
    public StaffMember password(String name, String password, String address) {
        attempts.requireAllowed(name, address);
        return first(of(StaffLogin.Password.class), login -> login.password(name, password)).orElseThrow(() -> {
            attempts.failed(name, address);
            return refused("Wrong name or password");
        });
    }

    /** The same with a token; empty if no login takes tokens or knows this one. */
    public Optional<StaffMember> token(String token, String address) {
        List<StaffLogin.Token> able = of(StaffLogin.Token.class);
        if (able.isEmpty()) {
            return Optional.empty();
        }
        attempts.requireAllowed(null, address);
        Optional<StaffMember> member = first(able, login -> login.token(token));
        if (member.isEmpty()) {
            attempts.failed(null, address);
        }
        return member;
    }

    /** Ends a browser sign-in. */
    public Optional<StaffMember> finish(StaffLogin.Browser login, StaffLogin.Attempt attempt, Map<String, String> parameters) {
        return first(List.of(login), each -> each.finish(attempt, parameters));
    }

    /** Sets a database user's password, with their current one or a setup code. */
    public void setPassword(String name, String currentOrCode, String password, String address) {
        StaffUsers all = users().orElseThrow(() -> new DomainException(new DomainError.NotFound("staff login", DatabaseLogin.ID)));
        attempts.requireAllowed(name, address);
        if (!transactions.inTransaction(dsl -> all.setPassword(dsl, name, currentOrCode, password))) {
            attempts.failed(name, address);
            throw refused("Wrong name, password or setup code");
        }
    }

    /** Whether a session may go on: its login is still on and says the same about the person as before. */
    public boolean stillValid(StaffMember member) {
        return logins.stream().filter(login -> login.id().equals(member.login())).findFirst().flatMap(login -> login.refresh(member))
                .filter(member::equals).isPresent();
    }

    private <T extends StaffLogin> List<T> of(Class<T> kind) {
        return logins.stream().filter(kind::isInstance).map(kind::cast).toList();
    }

    private static <T extends StaffLogin> Optional<StaffMember> first(List<T> logins, Function<T, Optional<StaffMember>> attempt) {
        boolean unavailable = false;
        for (T login : logins) {
            try {
                Optional<StaffMember> member = attempt.apply(login);
                if (member.isPresent()) {
                    return member;
                }
            } catch (StaffLogin.Unavailable e) {
                LOG.warn("Staff login {} cannot be used: {}", login.id(), e.getMessage(), e.getCause());
                unavailable = true;
            }
        }
        if (unavailable) {
            throw new DomainException(new DomainError.Unavailable("Signing in is not possible right now; try again in a moment"));
        }
        return Optional.empty();
    }

    private static DomainException refused(String message) {
        return new DomainException(new DomainError.Unauthenticated(message));
    }
}
