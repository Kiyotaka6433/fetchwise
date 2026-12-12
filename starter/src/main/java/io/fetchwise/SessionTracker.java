package io.fetchwise;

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
    private final Map<Session, State> open = new IdentityHashMap<>();

    SessionTracker(Predictor predictor, FetchwiseMetrics metrics, FanoutStats fanout) {
        this.predictor = predictor;
        this.metrics = metrics;
        this.fanout = fanout;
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

        CallRecord(CallContext context, List<?> roots) {
            this.context = context;
            this.roots = roots;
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
        Label label(List<?> roots, Set<Object> prefetched) {
            List<?> candidates = owners.isEmpty() ? path.owners(roots) : owners;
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
