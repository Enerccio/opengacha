package org.opengacha.persistence;

import org.jooq.DSLContext;

/** Work to run inside one database transaction. */
@FunctionalInterface
public interface TransactionWork<T> {

    T execute(DSLContext dsl);
}
