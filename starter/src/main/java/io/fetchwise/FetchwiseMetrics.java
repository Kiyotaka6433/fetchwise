package io.fetchwise;

import java.util.concurrent.atomic.AtomicLong;

/** Process-wide counters. Read them as deltas around a request or a benchmark phase. */
public final class FetchwiseMetrics {

    final AtomicLong trackedCalls = new AtomicLong();
    final AtomicLong skippedNoSession = new AtomicLong();
    final AtomicLong exploreCalls = new AtomicLong();
    final AtomicLong prefetchedPaths = new AtomicLong();
    final AtomicLong prefetchStatements = new AtomicLong();
    final AtomicLong labels = new AtomicLong();
    final AtomicLong labelsUsed = new AtomicLong();
    final AtomicLong labelsSkipped = new AtomicLong();
    final AtomicLong errors = new AtomicLong();
    final AtomicLong overheadNanos = new AtomicLong();
    final AtomicLong prefetchNanos = new AtomicLong();

    public Snapshot snapshot() {
        return new Snapshot(trackedCalls.get(), skippedNoSession.get(), exploreCalls.get(), prefetchedPaths.get(),
                prefetchStatements.get(), labels.get(), labelsUsed.get(), labelsSkipped.get(), errors.get(), overheadNanos.get(),
                prefetchNanos.get());
    }

    /**
     * @param labelsSkipped labels dropped because only fetchwise's own prefetches had initialized the path
     * @param overheadNanos time spent in fetchwise's own code, session-end labelling included, excluding the real query and the prefetch queries
     * @param prefetchNanos time spent running prefetch queries
     */
    public record Snapshot(long trackedCalls, long skippedNoSession, long exploreCalls, long prefetchedPaths,
                           long prefetchStatements, long labels, long labelsUsed, long labelsSkipped, long errors, long overheadNanos,
                           long prefetchNanos) {

        public Snapshot minus(Snapshot o) {
            return new Snapshot(trackedCalls - o.trackedCalls, skippedNoSession - o.skippedNoSession,
                    exploreCalls - o.exploreCalls, prefetchedPaths - o.prefetchedPaths,
                    prefetchStatements - o.prefetchStatements, labels - o.labels, labelsUsed - o.labelsUsed,
                    labelsSkipped - o.labelsSkipped,
                    errors - o.errors, overheadNanos - o.overheadNanos, prefetchNanos - o.prefetchNanos);
        }
    }
}
