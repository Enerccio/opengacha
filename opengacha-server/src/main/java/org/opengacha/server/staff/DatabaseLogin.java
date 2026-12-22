package org.opengacha.server.staff;

import java.util.Optional;
import java.util.stream.Collectors;
import org.opengacha.admin.StaffUser;
import org.opengacha.admin.StaffUsers;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.admin.AdminRole;

/** Users with a password in OpenGacha's database. */
final class DatabaseLogin implements StaffLogin.Password {

    static final String ID = "database";

    private final TransactionRunner transactions;
    private final StaffUsers users;

    DatabaseLogin(TransactionRunner transactions, StaffUsers users) {
        this.transactions = transactions;
        this.users = users;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Optional<StaffMember> password(String name, String password) {
        return transactions.inTransaction(dsl -> users.authenticate(dsl, name, password)).map(DatabaseLogin::member);
    }

    @Override
    public Optional<StaffMember> refresh(StaffMember member) {
        return transactions.inTransaction(dsl -> users.find(dsl, member.name())).filter(user -> !user.disabled()).map(DatabaseLogin::member);
    }

    private static StaffMember member(StaffUser user) {
        return new StaffMember(user.name(), user.roles().stream().map(AdminRole::valueOf).collect(Collectors.toSet()), ID, user.version());
    }
}
