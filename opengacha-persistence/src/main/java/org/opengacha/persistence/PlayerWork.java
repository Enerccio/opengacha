package org.opengacha.persistence;

/** Work to run inside one transaction that holds a player's lock. */
@FunctionalInterface
public interface PlayerWork<T> {

    T execute(PlayerTransaction tx);
}
