package org.opengacha.server.admin;

import static org.opengacha.server.admin.AdminApi.constant;
import static org.opengacha.server.admin.AdminApi.invalid;
import static org.opengacha.server.admin.AdminApi.lower;
import static org.opengacha.server.admin.AdminApi.required;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.opengacha.admin.StaffChange;
import org.opengacha.admin.StaffUser;
import org.opengacha.admin.StaffUsers;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.admin.AdminApi.Reason;
import org.opengacha.server.staff.StaffLogins;
import org.opengacha.server.staff.StaffMember;
import org.opengacha.server.staff.StaffSessions;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Signing in with a name and a password, and the users with a password in the database. */
@RestController
@RequestMapping("/admin")
class AdminStaffController {

    private final StaffLogins logins;
    private final StaffSessions sessions;
    private final TransactionRunner transactions;

    AdminStaffController(StaffLogins logins, StaffSessions sessions, TransactionRunner transactions) {
        this.logins = logins;
        this.sessions = sessions;
        this.transactions = transactions;
    }

    record SignIn(@Nullable String name, @Nullable String password) {
        @Override
        public String toString() {
            return "SignIn[name=" + name + "]"; // never the password
        }
    }

    record SignedIn(String token, @JsonProperty("expires_at") Instant expiresAt, String name, List<String> roles) {}

    /** @param password the current one, or a setup code */
    record NewPassword(@Nullable String name, @Nullable String password, @JsonProperty("new_password") @Nullable String newPassword) {
        @Override
        public String toString() {
            return "NewPassword[name=" + name + "]";
        }
    }

    record UserInfo(String name, List<String> roles, @JsonProperty("password_set") boolean passwordSet, boolean disabled) {
        static UserInfo of(StaffUser user) {
            return new UserInfo(user.name(), names(user.roles()), user.passwordSet(), user.disabled());
        }
    }

    record UsersResponse(List<UserInfo> users) {}

    record ChangeRequest(@Nullable String action, @Nullable String name, @Nullable List<String> roles, @Nullable String reason) {}

    /** @param setupCode for the user, to choose a password with; only in the answer to the approval */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ChangeInfo(@JsonProperty("change_id") UUID id, String action, String name, List<String> roles, String reason, String state,
            @JsonProperty("proposed_by") String proposedBy, @JsonProperty("proposed_at") Instant proposedAt,
            @JsonProperty("decided_by") @Nullable String decidedBy, @JsonProperty("decided_at") @Nullable Instant decidedAt,
            @JsonProperty("decision_reason") @Nullable String decisionReason, @JsonProperty("setup_code") @Nullable String setupCode) {
        static ChangeInfo of(StaffChange c, @Nullable String setupCode) {
            return new ChangeInfo(c.id(), lower(c.action()), c.name(), names(c.roles()), c.reason(), lower(c.state()), c.proposedBy(), c.proposedAt(),
                    c.decidedBy(), c.decidedAt(), c.decisionReason(), setupCode);
        }
    }

    record ChangesResponse(List<ChangeInfo> changes) {}

    private enum Decision { APPROVE, REJECT }

    @PostMapping("/sessions")
    SignedIn signIn(@RequestBody SignIn request, HttpServletRequest http) {
        if (!logins.passwords()) {
            throw new DomainException(new DomainError.NotFound("staff login", "password"));
        }
        StaffMember member = logins.password(required(request.name(), "name"), required(request.password(), "password"), http.getRemoteAddr());
        StaffSessions.Session session = sessions.start(member);
        return new SignedIn(session.token(), session.expiresAt(), member.name(), names(member.roles().stream().map(Enum::name).collect(Collectors.toSet())));
    }

    /** Ends the session whose token the request carries; other tokens are not ours to end. */
    @PostMapping("/sessions/end")
    void signOut(@RequestHeader("Authorization") String authorization) {
        sessions.end(authorization.substring("Bearer ".length()).strip());
    }

    /** Sets a password with the current one or a setup code, so it needs no session. */
    @PostMapping("/password")
    void password(@RequestBody NewPassword request, HttpServletRequest http) {
        logins.setPassword(required(request.name(), "name"), required(request.password(), "password"), required(request.newPassword(), "new_password"),
                http.getRemoteAddr());
    }

    @GetMapping("/staff")
    UsersResponse users() {
        return new UsersResponse(transactions.inTransaction(dsl -> staff().all(dsl)).stream().map(UserInfo::of).toList());
    }

    /** Shuts somebody out at once. */
    @PostMapping("/staff/{name}/disable")
    UserInfo disable(@PathVariable String name, @RequestBody Reason request) {
        Actor actor = AuthenticatedAdmin.current().actor();
        String reason = required(request.reason(), "reason");
        return UserInfo.of(transactions.inTransaction(dsl -> staff().disable(dsl, name, reason, actor)));
    }

    /** Asks for a new user, other roles, a new setup code or the end of a disabling. */
    @PostMapping("/staff-changes")
    ChangeInfo propose(@RequestBody ChangeRequest request) {
        Actor actor = AuthenticatedAdmin.current().actor();
        StaffChange.Action action = constant(StaffChange.Action.class, request.action(), "action");
        Set<String> roles = request.roles() == null ? Set.of()
                : request.roles().stream().map(role -> constant(AdminRole.class, role, "roles").name()).collect(Collectors.toSet());
        if (!roles.isEmpty() && action != StaffChange.Action.CREATE && action != StaffChange.Action.ROLES) {
            throw invalid("roles", "do not go with this action");
        }
        return ChangeInfo.of(transactions.inTransaction(dsl -> staff().propose(dsl, action, required(request.name(), "name"), roles,
                required(request.reason(), "reason"), actor)), null);
    }

    /** The changes waiting for a decision, oldest first; with {@code all=true} every one, newest first. */
    @GetMapping("/staff-changes")
    ChangesResponse changes(@RequestParam(defaultValue = "false") boolean all, @RequestParam(defaultValue = "100") int limit) {
        int max = AdminPlayersController.limit(limit);
        return new ChangesResponse(transactions.inTransaction(dsl -> all ? staff().changes(dsl, max) : staff().open(dsl)).stream()
                .map(change -> ChangeInfo.of(change, null)).toList());
    }

    @PostMapping("/staff-changes/{id}/{decision}")
    ChangeInfo decide(@PathVariable UUID id, @PathVariable String decision, @RequestBody(required = false) @Nullable Reason request) {
        Actor actor = AuthenticatedAdmin.current().actor();
        return switch (constant(Decision.class, decision, "decision")) {
            case APPROVE -> {
                StaffChange.Approved approved = transactions.inTransaction(dsl -> staff().approve(dsl, id, actor));
                yield ChangeInfo.of(approved.change(), approved.setupCode());
            }
            case REJECT -> ChangeInfo.of(transactions.inTransaction(dsl -> staff().reject(dsl, id, actor, request == null ? null : request.reason())), null);
        };
    }

    private StaffUsers staff() {
        return logins.users().orElseThrow(() -> new DomainException(new DomainError.NotFound("staff login", "database")));
    }

    private static List<String> names(Set<String> roles) {
        return Arrays.stream(AdminRole.values()).filter(role -> roles.contains(role.name())).map(AdminApi::lower).toList();
    }
}
