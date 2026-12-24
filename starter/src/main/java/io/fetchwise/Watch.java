package io.fetchwise;

import io.fetchwise.FetchwiseReport.Key;
import io.fetchwise.FetchwiseReport.RepeatKey;
import java.util.LinkedHashMap;
import java.util.Map;

/** The N+1 queries of the one request that this thread is serving, so that this very request can be replayed. */
final class Watch {

    private static final ThreadLocal<Watch> CURRENT = new ThreadLocal<>();

    /** Avoidable queries per association. */
    final Map<Key, Long> associations = new LinkedHashMap<>();
    /** Whether the arguments differed, per line that repeats a query. */
    final Map<RepeatKey, Boolean> repeats = new LinkedHashMap<>();
    boolean wrote;
    /** The statements the request really ran. */
    int statements;
    private long avoidable;

    static Watch start() {
        Watch watch = new Watch();
        CURRENT.set(watch);
        return watch;
    }

    static void stop() {
        CURRENT.remove();
    }

    static Watch current() {
        return CURRENT.get();
    }

    static void saw(Key key, long queries) {
        Watch watch = CURRENT.get();
        if (watch != null && queries > 1) {
            watch.associations.merge(key, queries - 1, Long::sum);
            watch.avoidable += queries - 1;
        }
    }

    static void saw(RepeatKey key, long queries, boolean varied) {
        Watch watch = CURRENT.get();
        if (watch != null && queries > 1) {
            watch.repeats.merge(key, varied, Boolean::logicalOr);
            watch.avoidable += queries - 1;
        }
    }

    long avoidable() {
        return avoidable;
    }

    /** All findings of one request have its endpoint. */
    String endpoint() {
        return !associations.isEmpty() ? associations.keySet().iterator().next().endpoint()
                : repeats.keySet().iterator().next().endpoint();
    }
}
