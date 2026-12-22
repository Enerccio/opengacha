package org.opengacha.promo;

/**
 * Slows down guessing: counts wrong codes per subject (a player, an address) and refuses once there
 * were too many.
 */
public interface AttemptLimiter {

    /** @throws org.opengacha.common.error.DomainException {@code RateLimited} while the subject is locked out */
    void check(String subject);

    /** Counts a wrong code. */
    void failed(String subject);
}
