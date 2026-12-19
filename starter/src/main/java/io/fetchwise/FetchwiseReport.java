package io.fetchwise;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The N+1 queries seen so far: which repository call returned the entities, who called it, which
 * association was then loaded piece by piece, and what would fix it.
 *
 * <p>It is filled when a Hibernate session ends, from the paths that were left lazy, so it is complete
 * only in {@link FetchwiseProperties.Mode#OBSERVE}; in the other modes it lists what is still lazy
 * after prefetching. Query counts are worked out from the entities that got loaded, not read from the
 * database. An association loaded by an explicit query of the application is counted as a lazy load.
 */
public final class FetchwiseReport {

    /** Endpoint names include query parameter names, which clients choose, so the table is capped. */
    static final int MAX_KEYS = 20_000;

    private final Map<Key, Stats> stats = new ConcurrentHashMap<>();

    /** @param collections how many of the path's hops are collections */
    record Key(String repositoryMethod, String calledFrom, String endpoint, String entity, String path,
               int collections, boolean paged) {
    }

    private static final class Stats {
        long calls;
        long used;
        long queries;
        long avoidable;
    }

    /**
     * Adds one repository call. Returns the finding the moment this association has become one, that is
     * on the call that brings its uses to {@code announceAt}, and null otherwise.
     */
    Finding add(Key key, boolean used, long queries, int announceAt) {
        Stats s = stats.get(key);
        if (s == null) {
            if (stats.size() >= MAX_KEYS) {
                return null;
            }
            s = stats.computeIfAbsent(key, k -> new Stats());
        }
        synchronized (s) {
            s.calls++;
            if (!used) {
                return null;
            }
            s.used++;
            s.queries += queries;
            s.avoidable += Math.max(0, queries - 1);
            return s.used == announceAt && s.avoidable > 0 ? finding(key, s) : null;
        }
    }

    /**
     * One association loaded with more queries than it needs.
     *
     * @param endpoint         the HTTP endpoint with its parameter names, or "none" outside a request
     * @param calls            times the repository method was called from here with this association lazy
     * @param callsThatReadIt  how many of those calls went on to read it
     * @param extraQueries     lazy-loading queries those calls caused, after Hibernate's batching
     * @param avoidableQueries how many fewer it would be with one query per call
     */
    public record Finding(String repositoryMethod, String calledFrom, String endpoint, String association,
                          long calls, long callsThatReadIt, long extraQueries, long avoidableQueries,
                          String suggestion) {

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%s, called from %s%s%n"
                            + "    loads %s one piece at a time: %.1f extra queries per call (%d of %d calls read it)%n"
                            + "    fix: %s",
                    repositoryMethod, calledFrom, endpoint.equals("none") ? "" : " [" + endpoint + "]",
                    association, extraQueries / (double) callsThatReadIt, callsThatReadIt, calls, suggestion);
        }
    }

    /** Findings with at least one avoidable query, the most wasteful first. */
    public List<Finding> findings() {
        return stats.entrySet().stream()
                .map(e -> {
                    synchronized (e.getValue()) {
                        return finding(e.getKey(), e.getValue());
                    }
                })
                .filter(f -> f.avoidableQueries() > 0)
                .sorted(Comparator.comparingLong(Finding::avoidableQueries).reversed()
                        .thenComparing(Finding::repositoryMethod).thenComparing(Finding::association)
                        .thenComparing(Finding::calledFrom).thenComparing(Finding::endpoint))
                .toList();
    }

    /** Forgets everything, e.g. between two tests. */
    public void reset() {
        stats.clear();
    }

    private static Finding finding(Key key, Stats s) {
        return new Finding(key.repositoryMethod(), key.calledFrom(), readable(key.endpoint()), key.entity() + "." + key.path(),
                s.calls, s.used, s.queries, s.avoidable, suggestion(key));
    }

    /** {@code "GET /owners?"} without its empty parameter list; "none" if no controller was matched. */
    static String readable(String endpoint) {
        String e = endpoint.endsWith("?") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
        return e.endsWith(" ?") || e.contains(" ??") ? "none" : e;
    }

    /**
     * An entity graph joins the association into the query. That is wrong in two cases: with a page
     * Hibernate would fetch every row and cut the page in memory, and two joined lists fail or multiply rows.
     */
    private static String suggestion(Key key) {
        if (key.collections() > 1) {
            return "set spring.jpa.properties.hibernate.default_batch_fetch_size (an entity graph would join two"
                    + " collections and multiply the rows)";
        }
        if (key.collections() == 1 && key.paged()) {
            return "set spring.jpa.properties.hibernate.default_batch_fetch_size (an entity graph would cut the page"
                    + " in memory)";
        }
        return "@EntityGraph(attributePaths = \"" + key.path() + "\") on " + key.repositoryMethod();
    }

    @Override
    public String toString() {
        List<Finding> findings = findings();
        if (findings.isEmpty()) {
            return "fetchwise report: no N+1 queries seen after repository calls";
        }
        StringBuilder out = new StringBuilder("fetchwise report: ").append(findings.size())
                .append(findings.size() == 1 ? " N+1 query pattern" : " N+1 query patterns");
        for (int i = 0; i < findings.size(); i++) {
            out.append(System.lineSeparator()).append(i + 1).append(". ").append(findings.get(i));
        }
        return out.toString();
    }
}
