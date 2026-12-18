package org.opengacha.engine.table;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.value.Ppm;

/**
 * One branch of a {@link Distribution.Split}.
 *
 * @param guarantee catch-up: after this many rolls of the split that went to other branches, the
 *     next one takes this branch. Null for none.
 */
public record Branch(BranchId id, Ppm share, @Nullable Guarantee guarantee, Distribution then) {

    public Branch {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(share, "share");
        Objects.requireNonNull(then, "then");
        if (share.isZero()) {
            throw new IllegalArgumentException("Share of branch " + id + " must be above 0");
        }
    }
}
