package org.opengacha.server.staff;

import java.net.URI;
import java.util.Map;
import java.util.Optional;

/**
 * One way for operators to sign in. It implements the kinds it can do. An empty answer means that
 * it does not let this person in; for a service that does not answer, throw {@link Unavailable}.
 */
public sealed interface StaffLogin permits StaffLogin.Password, StaffLogin.Token, StaffLogin.Browser {

    /** Its name in the configuration, in addresses and in sessions. */
    String id();

    /** The operator as they are now, during a session; empty ends it. Only for a login that can tell cheaply. */
    default Optional<StaffMember> refresh(StaffMember member) {
        return Optional.of(member);
    }

    /** With a name and a password: the console's form and {@code POST /admin/sessions}. */
    non-sealed interface Password extends StaffLogin {
        Optional<StaffMember> password(String name, String password);
    }

    /** With a token somebody else issued: the console's form and the admin API's bearer tokens. */
    non-sealed interface Token extends StaffLogin {
        Optional<StaffMember> token(String token);
    }

    /** By sending the browser to another site, which sends it back with proof: the console only. */
    non-sealed interface Browser extends StaffLogin {

        /** What the button says. */
        String label();

        /** Where to send the browser. */
        URI start(Attempt attempt);

        /** @param parameters what the browser came back with; its {@code state} has been checked */
        Optional<StaffMember> finish(Attempt attempt, Map<String, String> parameters);
    }

    /**
     * One sign-in, remembered in the browser's session until it comes back.
     *
     * @param callback where the other site must send the browser
     * @param state unguessable; must come back as the parameter {@code state}
     * @param secret unguessable, and never given to the browser
     */
    record Attempt(URI callback, String state, String secret) {}

    /** The service behind the login gives no useful answer. */
    final class Unavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }

        public Unavailable(String message) {
            super(message);
        }
    }
}
