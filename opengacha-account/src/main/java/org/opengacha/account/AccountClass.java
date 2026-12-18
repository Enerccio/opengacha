package org.opengacha.account;

/**
 * What kind of account this is (design §11.5). Only reporting and admin limits depend on it,
 * never rates or gameplay: an internal account must never look different in game.
 */
public enum AccountClass {
    PLAYER,
    TESTER,
    STREAMER,
    STAFF;

    /** Grants to and pulls by internal accounts are tagged so reports can exclude them. */
    public boolean internal() {
        return this != PLAYER;
    }
}
