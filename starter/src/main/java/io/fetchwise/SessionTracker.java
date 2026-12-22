package io.fetchwise;

import io.fetchwise.FetchwiseReport.Finding;
import io.fetchwise.context.CallContext;
import io.fetchwise.model.AssociationPath;
import io.fetchwise.predict.FanoutStats;
import io.fetchwise.predict.Predictor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.hibernate.SessionEventListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Holds the paths each call left lazy until the Hibernate session ends, then labels them: a path
 * counts as used if it became loaded after the call returned. Labelling at session end, not at
 * commit, catches lazy loads in the view layer when open-in-view is on.
 *
 * <p>fetchwise's own prefetches also initialize collections and proxies, and those can be reached
 * through other paths (a user prefetched as a favoriter may also be an article's author). Every value
 * a prefetch initialized is remembered per session, and a label whose only evidence is such a value
 * is skipped: otherwise the predictor learns from its own actions and over-fetching feeds itself.
 */
final class SessionTracker {

    private static final Logger log = LoggerFactory.getLogger(SessionTracker.class);

    private final Predictor predictor;
    private final FetchwiseMetrics metrics;
    private final FanoutStats fanout;
    private final FetchwiseReport report;
    private final int lazyBatchSize;
    private final int announceAt;
    private final Map<Session, State> open = new IdentityHashMap<>();

    /**
     * @param lazyBatchSize Hibernate's batch size for lazy loads, to turn loads into queries
     * @param announceAt    log an N+1 once, when this many calls have shown it; 0 never logs
     */
    SessionTracker(Predictor predictor, FetchwiseMetrics metrics, FanoutStats fanout, FetchwiseReport report,
                   int lazyBatchSize, int announceAt) {
        this.predictor = predictor;
        this.metrics = metrics;
        this.fanout = fanout;
        this.report = report;
        this.lazyBatchSize = lazyBatchSize;
        this.announceAt = announceAt;
    }

    /** What one session has seen so far. */
    private static final class State {
        final List<CallRecord> records = new ArrayList<>();
        final Set<Object> prefetched = Collections.newSetFromMap(new IdentityHashMap<>());
    }

    void add(Session session, CallRecord record) {
        State state = state(session);
        synchronized (state) {
            state.records.add(record);
        }
    }

    /** Remembers the values a prefetch of {@code path} initialized on {@code owners}. */
    void markPrefetched(Session session, AssociationPath path, List<?> owners) {
        State state = state(session);
        synchronized (state) {
            for (Object owner : owners) {
                Object value = path.read(owner);
                if (value != null && value != AssociationPath.UNREACHABLE) {
                    state.prefetched.add(value);
                }
            }
        }
    }

    private State state(Session session) {
        State state;
        boolean first;
        synchronized (open) {
            state = open.get(session);
            first = state == null;
            if (first) {
                state = new State();
                open.put(session, state);
            }
        }
        if (first) {
            session.addEventListeners(new SessionEventListener() {
                @Override
                public void end() {
                    complete(session);
                }
            });
        }
        return state;
    }

    int openSessions() {
        synchronized (open) {
            return open.size();
        }
    }

    private void complete(Session session) {
        State state;
        synchronized (open) {
            state = open.remove(session);
        }
        if (state == null) {
            return;
        }
        long start = System.nanoTime();
        // Values already counted as a lazy load: two calls may have returned the same entities.
        Set<Object> counted = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            for (CallRecord record : state.records) {
                for (Pending pending : record.pending) {
                    if (pending.owners.isEmpty() && pending.path.depth() > 1) {
                        // Deferred: the parent was lazy at call time. If it got loaded, note the fan-out.
                        List<Object> owners = pending.path.owners(record.roots);
                        if (!owners.isEmpty()) {
                            fanout.record(record.context, pending.path.path(), pending.path.lazyLoads(owners));
                        }
                    }
                    Label label = pending.label(record.roots, state.prefetched);
                    if (log.isTraceEnabled()) {
                        log.trace("label {} {} at {} [{}]: {}", record.context.callSite(), pending.path.path(),
                                record.context.endpoint(), record.roots.size(), label);
                    }
                    if (label == Label.UNKNOWN) {
                        metrics.labelsSkipped.incrementAndGet();
                        continue;
                    }
                    boolean used = label == Label.USED;
                    predictor.update(record.context, pending.path.path(), used);
                    metrics.labels.incrementAndGet();
                    if (used) {
                        metrics.labelsUsed.incrementAndGet();
                    }
                    int loads = used ? pending.newLoads(record.roots, state.prefetched, counted) : 0;
                    Finding found = report.add(record.key(pending.path), used,
                            (loads + lazyBatchSize - 1) / lazyBatchSize, announceAt);
                    if (found != null) {
                        log.info("N+1 queries: {}", found);
                    }
                }
            }
        } catch (RuntimeException e) {
            metrics.errors.incrementAndGet();
            log.warn("fetchwise could not label a session", e);
        } finally {
            metrics.overheadNanos.addAndGet(System.nanoTime() - start);
        }
    }

    enum Label { USED, UNUSED, UNKNOWN }

    /** One repository call and the candidate paths it did not prefetch. */
    static final class CallRecord {
        final CallContext context;
        final List<?> roots;
        final List<Pending> pending = new ArrayList<>();
        final String rootName;
        final boolean paged;

        CallRecord(CallContext context, List<?> roots, String rootName, boolean paged) {
            this.context = context;
            this.roots = roots;
            this.rootName = rootName;
            this.paged = paged;
        }

        FetchwiseReport.Key key(AssociationPath path) {
            String site = context.callSite();
            int at = site.indexOf('@');
            int collections = 0;
            for (AssociationPath p = path; p != null; p = p.parent()) {
                collections += p.isCollection() ? 1 : 0;
            }
            return new FetchwiseReport.Key(site.substring(0, at), site.substring(at + 1), context.endpoint(),
                    rootName, path.path(), collections, paged, false);
        }
    }

    /**
     * A path left lazy. {@code owners} are the owners that were not loaded when the call returned.
     * When it is empty the owners weren't reachable yet (the parent path was lazy), so the label is
     * decided from whatever is reachable at session end.
     *
     * <p>"Used" means the app walked the path for at least half of the owners. The decision rule
     * values a used path at about one lazy load per owner, and a path touched for one owner out of
     * twenty cost one lazy load, not twenty. That case also comes up through a different route: the
     * signed-in user's own favourites are loaded by the app, and the same user is one of an
     * article's twenty favoriters, which would otherwise label the article's
     * {@code userFavorited.articleFavorited} as used.
     */
    record Pending(AssociationPath path, List<Object> owners) {
        private List<?> candidates(List<?> roots) {
            return owners.isEmpty() ? path.owners(roots) : owners;
        }

        /** Distinct values the app loaded that no earlier call has counted; adds them to {@code counted}. */
        int newLoads(List<?> roots, Set<Object> prefetched, Set<Object> counted) {
            int loads = 0;
            for (Object owner : candidates(roots)) {
                Object value = path.read(owner);
                if (value != null && value != AssociationPath.UNREACHABLE && Hibernate.isInitialized(value)
                        && !prefetched.contains(value) && counted.add(value)) {
                    loads++;
                }
            }
            return loads;
        }

        Label label(List<?> roots, Set<Object> prefetched) {
            List<?> candidates = candidates(roots);
            int total = 0;
            int used = 0;
            int ours = 0;
            for (Object owner : candidates) {
                Object value = path.read(owner);
                if (value == null) {
                    continue; // a null to-one: nothing to load either way
                }
                total++;
                if (value == AssociationPath.UNREACHABLE || !Hibernate.isInitialized(value)) {
                    continue;
                }
                if (prefetched.contains(value)) {
                    ours++;
                } else {
                    used++;
                }
            }
            if (total == 0) {
                return Label.UNUSED;
            }
            if (2 * used >= total) {
                return Label.USED;
            }
            // Our own prefetches account for enough of the loaded values that we can't tell.
            return ours > 0 && 2 * (used + ours) >= total ? Label.UNKNOWN : Label.UNUSED;
        }
    }
}
