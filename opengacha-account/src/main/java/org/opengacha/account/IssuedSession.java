package org.opengacha.account;

/**
 * A new session and its token. The token is shown to the client once; only its hash is stored, so
 * it can't be recovered from the store.
 */
public record IssuedSession(String token, Session session) {

    @Override
    public String toString() {
        return "IssuedSession[token=<hidden>, session=" + session + "]";
    }
}
