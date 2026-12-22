package org.opengacha.console;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.opengacha.server.admin.AdminRole;
import org.opengacha.server.staff.StaffLogin;
import org.opengacha.server.staff.StaffMember;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

/** The users under {@code opengacha.console.users}. */
final class ConfiguredLogin implements StaffLogin.Password {

    private static final String ID = "console";

    private final PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
    private final Map<String, ConsoleProperties.User> users = new HashMap<>();
    /** Compared with when there is no such user, so that the time it takes does not tell. */
    private final String nobody = encoder.encode("nobody has this password");

    ConfiguredLogin(ConsoleProperties properties) {
        for (ConsoleProperties.User user : properties.configuredUsers()) {
            member(user); // fails now if a role is wrong
            if (users.putIfAbsent(user.name(), user) != null) {
                throw new IllegalStateException("opengacha.console.users: " + user.name() + " is there twice");
            }
        }
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Optional<StaffMember> password(String name, String password) {
        ConsoleProperties.User user = users.get(name);
        boolean right = encoder.matches(password, user == null ? nobody : user.password());
        return right && user != null ? Optional.of(member(user)) : Optional.empty();
    }

    private static StaffMember member(ConsoleProperties.User user) {
        Set<AdminRole> roles = user.roles() == null || user.roles().isEmpty() ? Set.of(AdminRole.ADMIN)
                : user.roles().stream().map(AdminRole::valueOf).collect(Collectors.toSet());
        return new StaffMember(user.name(), roles, ID, 0);
    }
}
