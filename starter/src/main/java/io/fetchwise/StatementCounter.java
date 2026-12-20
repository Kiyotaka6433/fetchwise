package io.fetchwise;

import org.hibernate.SessionEventListener;

/**
 * Counts the statements each thread runs, in whatever session. Hibernate creates one per session, by
 * name, in OBSERVE mode ({@code hibernate.session.events.auto}). It is public only for that.
 */
public final class StatementCounter implements SessionEventListener {

    private static final ThreadLocal<int[]> COUNT = ThreadLocal.withInitial(() -> new int[1]);

    static int onThisThread() {
        return COUNT.get()[0];
    }

    @Override
    public void jdbcExecuteStatementEnd() {
        COUNT.get()[0]++;
    }
}
