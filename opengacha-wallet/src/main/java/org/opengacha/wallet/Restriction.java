package org.opengacha.wallet;

/** Which lots a spend may use, for offers that take only paid or only free currency. */
public enum Restriction {
    ANY,
    PAID_ONLY,
    FREE_ONLY;

    boolean allows(LotKind kind) {
        return switch (this) {
            case ANY -> true;
            case PAID_ONLY -> kind == LotKind.PAID;
            case FREE_ONLY -> kind == LotKind.FREE;
        };
    }
}
