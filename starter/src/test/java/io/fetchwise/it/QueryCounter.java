package io.fetchwise.it;

import jakarta.persistence.EntityManagerFactory;
import java.util.function.IntSupplier;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

/** Counts SQL statements around a block. Deterministic, unlike timings. */
final class QueryCounter {

    private final Statistics stats;

    QueryCounter(EntityManagerFactory emf) {
        this.stats = emf.unwrap(SessionFactory.class).getStatistics();
    }

    long count(IntSupplier block) {
        long before = stats.getPrepareStatementCount();
        block.getAsInt();
        return stats.getPrepareStatementCount() - before;
    }

    long entitiesLoaded(Class<?> entity, Runnable block) {
        long before = stats.getEntityStatistics(entity.getName()).getLoadCount();
        block.run();
        return stats.getEntityStatistics(entity.getName()).getLoadCount() - before;
    }

    long flushes(Runnable block) {
        long before = stats.getFlushCount();
        block.run();
        return stats.getFlushCount() - before;
    }
}
