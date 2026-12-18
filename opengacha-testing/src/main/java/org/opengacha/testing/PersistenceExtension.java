package org.opengacha.testing;

import java.time.Clock;
import java.util.Set;
import org.jooq.DSLContext;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ExtensionContext.Namespace;
import org.junit.jupiter.api.extension.ExtensionContext.Store;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.opengacha.persistence.TransactionRunner;

/** Implements {@link PersistenceTest}: resets the shared database and resolves test parameters. */
public final class PersistenceExtension implements BeforeEachCallback, ParameterResolver {

    private static final Namespace NAMESPACE = Namespace.create(PersistenceExtension.class);

    private static final Set<Class<?>> SUPPORTED = Set.of(
            PostgresFixture.class,
            TransactionRunner.class,
            DSLContext.class,
            TestData.class,
            MutableClock.class,
            Clock.class);

    @Override
    public void beforeEach(ExtensionContext context) {
        PostgresFixture.shared().reset();
    }

    @Override
    public boolean supportsParameter(ParameterContext parameterContext, ExtensionContext extensionContext) {
        return SUPPORTED.contains(parameterContext.getParameter().getType());
    }

    @Override
    public Object resolveParameter(ParameterContext parameterContext, ExtensionContext extensionContext) {
        Class<?> type = parameterContext.getParameter().getType();
        PostgresFixture fixture = PostgresFixture.shared();
        if (type == PostgresFixture.class) {
            return fixture;
        }
        if (type == TransactionRunner.class) {
            return fixture.runner();
        }
        if (type == DSLContext.class) {
            return fixture.dsl();
        }
        if (type == MutableClock.class || type == Clock.class) {
            return clock(extensionContext);
        }
        if (type == TestData.class) {
            return store(extensionContext)
                    .computeIfAbsent(
                            TestData.class, key -> new TestData(fixture, clock(extensionContext)), TestData.class);
        }
        throw new IllegalStateException("Unsupported parameter type: " + type);
    }

    private static MutableClock clock(ExtensionContext context) {
        return store(context)
                .computeIfAbsent(MutableClock.class, key -> MutableClock.atDefaultStart(), MutableClock.class);
    }

    /** The clock and test data live per test method, shared by its lifecycle methods. */
    private static Store store(ExtensionContext context) {
        return context.getStore(NAMESPACE);
    }
}
