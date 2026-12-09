package io.fetchwise;

import io.fetchwise.context.CallContext;
import io.fetchwise.model.AssociationPath;
import io.fetchwise.predict.FanoutStats;
import io.fetchwise.predict.Predictor;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.hibernate.Session;
import org.hibernate.SessionEventListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Holds the paths each call left lazy until the Hibernate session ends, then labels them: a path
 * counts as used if it became loaded after the call returned. Labelling at session end, not at
 * commit, catches lazy loads in the view layer when open-in-view is on.
 */
final class SessionTracker {

    private static final Logger log = LoggerFactory.getLogger(SessionTracker.class);

    private final Predictor predictor;
    private final FetchwiseMetrics metrics;
    private final FanoutStats fanout;
    private final Map<Session, List<CallRecord>> open = new IdentityHashMap<>();

    SessionTracker(Predictor predictor, FetchwiseMetrics metrics, FanoutStats fanout) {
        this.predictor = predictor;
        this.metrics = metrics;
        this.fanout = fanout;
    }

    void add(Session session, CallRecord record) {
        boolean first;
        synchronized (open) {
            List<CallRecord> records = open.get(session);
            first = records == null;
            if (first) {
                records = new ArrayList<>();
                open.put(session, records);
            }
            records.add(record);
        }
        if (first) {
            session.addEventListeners(new SessionEventListener() {
                @Override
                public void end() {
                    complete(session);
                }
            });
        }
    }

    int openSessions() {
        synchronized (open) {
            return open.size();
        }
    }

    private void complete(Session session) {
        List<CallRecord> records;
        synchronized (open) {
            records = open.remove(session);
        }
        if (records == null) {
            return;
        }
        try {
            for (CallRecord record : records) {
                for (Pending pending : record.pending) {
                    boolean used = pending.wasUsed(record.roots);
                    if (pending.owners.isEmpty() && pending.path.depth() > 1) {
                        // Deferred: the parent was lazy at call time. If it got loaded, note the fan-out.
                        int owners = pending.path.owners(record.roots).size();
                        if (owners > 0) {
                            fanout.record(record.context, pending.path.path(), owners);
                        }
                    }
                    predictor.update(record.context, pending.path.path(), used);
                    metrics.labels.incrementAndGet();
                    if (used) {
                        metrics.labelsUsed.incrementAndGet();
                    }
                }
            }
        } catch (RuntimeException e) {
            metrics.errors.incrementAndGet();
            log.warn("fetchwise could not label a session", e);
        }
    }

    /** One repository call and the candidate paths it did not prefetch. */
    static final class CallRecord {
        final CallContext context;
        final List<?> roots;
        final List<Pending> pending = new ArrayList<>();

        CallRecord(CallContext context, List<?> roots) {
            this.context = context;
            this.roots = roots;
        }
    }

    /**
     * A path left lazy. {@code owners} are the owners that were not loaded when the call returned.
     * When it is empty the owners weren't reachable yet (the parent path was lazy), so the label is
     * decided from whatever is reachable at session end.
     */
    record Pending(AssociationPath path, List<Object> owners) {
        boolean wasUsed(List<?> roots) {
            List<?> candidates = owners.isEmpty() ? path.owners(roots) : owners;
            for (Object owner : candidates) {
                if (path.isUsedOn(owner)) {
                    return true;
                }
            }
            return false;
        }
    }
}
