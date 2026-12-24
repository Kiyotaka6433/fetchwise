package io.fetchwise;

import io.fetchwise.context.CallContext;
import io.fetchwise.model.AssociationPath;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hibernate.Version;

/**
 * The N+1 queries seen so far, who causes them and what would fix each one. There are three kinds: an
 * association loaded piece by piece after a repository call, an EAGER association loaded piece by piece
 * during the call, and a repository method called in a loop.
 *
 * <p>It is filled when a Hibernate session ends and is complete only in
 * {@link FetchwiseProperties.Mode#OBSERVE}. The other modes list the associations that are still lazy
 * after prefetching, and no repeated calls. Query counts for associations are worked out from the
 * entities that got loaded, not read from the database, and an association loaded by an explicit query
 * of the application counts as a lazy load.
 */
public final class FetchwiseReport {

    /** Endpoint names include query parameter names, which clients choose, so the table is capped. */
    static final int MAX_KEYS = 20_000;

    private static final boolean LIMITS_JOINED_LISTS_IN_SQL = limitsJoinedListsInSql(Version.getVersionString());

    private final Map<Key, Stats> stats = new ConcurrentHashMap<>();
    private final Map<RepeatKey, Stats> repeats = new ConcurrentHashMap<>();
    private final Map<String, Tried> proofs = new ConcurrentHashMap<>();
    private final Set<Broken> broken = ConcurrentHashMap.newKeySet();

    /**
     * @param collections how many of the path's hops are collections
     * @param embedded    one of those collections is inside an embeddable
     * @param eager       the path is mapped EAGER and was loaded during the call
     */
    record Key(String repositoryMethod, String calledFrom, String endpoint, String entity, String path,
               int collections, boolean embedded, boolean paged, boolean eager) {

        Key(String repositoryMethod, String calledFrom, String endpoint, String entity, String path,
            int collections, boolean paged, boolean eager) {
            this(repositoryMethod, calledFrom, endpoint, entity, path, collections, false, paged, eager);
        }

        static Key of(CallContext context, String entity, AssociationPath path, boolean paged, boolean eager) {
            String site = context.callSite();
            int at = site.indexOf('@');
            int collections = 0;
            boolean embedded = false;
            for (AssociationPath p = path; p != null; p = p.parent()) {
                if (p.isCollection()) {
                    collections++;
                    embedded |= p.relativePath().contains(".");
                }
            }
            return new Key(site.substring(0, at), site.substring(at + 1), context.endpoint(), entity, path.path(),
                    collections, embedded, paged, eager);
        }
    }

    /** A line of the application that calls a repository method, or runs SQL without one: then {@code direct} says how. */
    record RepeatKey(String repositoryMethod, String calledFrom, String endpoint, DirectQuery direct) {

        RepeatKey(String repositoryMethod, String calledFrom, String endpoint) {
            this(repositoryMethod, calledFrom, endpoint, null);
        }
    }

    private static final class Stats {
        long calls;
        long used;
        long queries;
        long avoidable;
        /** For repeated queries: the arguments were not always the same. */
        boolean varied;

        /** Whether this brought the uses to {@code announceAt}. */
        boolean add(boolean used, long queries, int announceAt) {
            calls++;
            if (!used) {
                return false;
            }
            this.used++;
            this.queries += queries;
            avoidable += Math.max(0, queries - 1);
            return this.used == announceAt && avoidable > 0;
        }
    }

    /**
     * Adds one repository call. Returns the finding the moment this association has become one, that is
     * on the call that brings its uses to {@code announceAt}, and null otherwise.
     */
    Finding add(Key key, boolean used, long queries, int announceAt) {
        if (used) {
            Watch.saw(key, queries);
        }
        Stats s = statsFor(stats, key);
        if (s == null) {
            return null;
        }
        synchronized (s) {
            return s.add(used, queries, announceAt) ? finding(key, s) : null;
        }
    }

    /**
     * Adds one request or transaction in which this line ran queries.
     *
     * @param queries how many of them were a loop, 0 for none
     * @param varied  whether their arguments differed
     */
    Finding addRepeats(RepeatKey key, long queries, boolean varied, int announceAt) {
        Watch.saw(key, queries, varied);
        Stats s = statsFor(repeats, key);
        if (s == null) {
            return null;
        }
        synchronized (s) {
            s.varied |= varied && queries > 0;
            return s.add(queries > 0, queries, announceAt) ? finding(key, s) : null;
        }
    }

    /** Null once the table is full. */
    private static <K> Stats statsFor(Map<K, Stats> table, K key) {
        Stats s = table.get(key);
        return s != null || table.size() >= MAX_KEYS ? s : table.computeIfAbsent(key, k -> new Stats());
    }

    public enum Kind {
        /** An association read after the call, loaded with one query per entity or batch. */
        LAZY_ASSOCIATION,
        /** An EAGER association that Hibernate loaded during the call, with one query per entity or batch. */
        EAGER_ASSOCIATION,
        /** The same line runs a repository method again and again with the same arguments. */
        SAME_QUERY,
        /** The same line runs a repository method once for each of several values. */
        QUERY_PER_VALUE,
        /** The same line causes the same SQL again and again without a repository. */
        REPEATED_SQL
    }

    /**
     * One place that runs more queries than it needs.
     *
     * @param calledFrom       the application method; for a repeated query with its line number
     * @param endpoint         the HTTP endpoint with its parameter names, or "none" outside a request
     * @param association      the association loaded piece by piece, or null for a repeated query
     * @param calls            for an association, calls of the repository method from here that left it lazy;
     *                         for a repeated query, requests or transactions in which this line ran it
     * @param affectedCalls    how many of those went on to read the association, or repeated the query
     * @param extraQueries     the queries that loaded the association, or the repeated ones, over all calls
     * @param avoidableQueries how many fewer it would be with one query per affected call
     */
    public record Finding(Kind kind, String repositoryMethod, String calledFrom, String endpoint, String association,
                          long calls, long affectedCalls, long extraQueries, long avoidableQueries,
                          String suggestion) {

        @Override
        public String toString() {
            boolean request = !endpoint.equals("none");
            double each = extraQueries / (double) affectedCalls;
            String unit = request ? "request" : "transaction";
            String what = switch (kind) {
                case LAZY_ASSOCIATION -> String.format(Locale.ROOT,
                        "loads %s one piece at a time: %.1f extra queries per call (%d of %d calls read it)",
                        association, each, affectedCalls, calls);
                case EAGER_ASSOCIATION -> String.format(Locale.ROOT,
                        "loads %s, mapped EAGER, one piece at a time during the call: %.1f extra queries per call"
                                + " (%d of %d calls)", association, each, affectedCalls, calls);
                case SAME_QUERY -> String.format(Locale.ROOT, "runs the same query %.1f times per %s (%d of %d %ss)",
                        each, unit, affectedCalls, calls, unit);
                case REPEATED_SQL -> String.format(Locale.ROOT, "runs the same SQL %.1f times per %s (%d of %d %ss)",
                        each, unit, affectedCalls, calls, unit);
                case QUERY_PER_VALUE -> String.format(Locale.ROOT, "runs one query per value: %.1f per %s (%d of %d %ss)",
                        each, unit, affectedCalls, calls, unit);
            };
            return String.format(Locale.ROOT, "%s, called from %s%s%n    %s%n    fix: %s",
                    repositoryMethod, calledFrom, request ? " [" + endpoint + "]" : "", what, suggestion);
        }
    }

    /** Findings with at least one avoidable query, the most wasteful first. */
    public List<Finding> findings() {
        return Stream.concat(
                        stats.entrySet().stream().map(e -> {
                            synchronized (e.getValue()) {
                                return finding(e.getKey(), e.getValue());
                            }
                        }),
                        repeats.entrySet().stream().map(e -> {
                            synchronized (e.getValue()) {
                                return finding(e.getKey(), e.getValue());
                            }
                        }))
                .filter(f -> f.avoidableQueries() > 0)
                .sorted(Comparator.comparingLong(Finding::avoidableQueries).reversed()
                        .thenComparing(Finding::repositoryMethod)
                        .thenComparing(Finding::association, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(Finding::calledFrom).thenComparing(Finding::endpoint))
                .toList();
    }

    /** An application method that ran queries, and in how many requests or transactions at least. */
    record Seen(String endpoint, String calledFrom, long times) {
    }

    /**
     * What ran at all, with or without a finding, so that a finding that is gone can be told from code that
     * did not run yet. Filled only in {@link FetchwiseProperties.Mode#OBSERVE}.
     */
    List<Seen> seen() {
        Map<List<String>, Long> times = new TreeMap<>(
                Comparator.<List<String>, String>comparing(k -> k.get(0)).thenComparing(k -> k.get(1)));
        repeats.forEach((key, s) -> {
            synchronized (s) {
                // Several lines of one method run in the same requests, so the busiest one counts.
                times.merge(List.of(readable(key.endpoint()), withoutLine(withoutLambda(key.calledFrom()))),
                        s.calls, Math::max);
            }
        });
        return times.entrySet().stream().map(e -> new Seen(e.getKey().get(0), e.getKey().get(1), e.getValue()))
                .toList();
    }

    void addProof(Proof proof) {
        addProof(proof, List.of());
    }

    /**
     * @param graphs the entity graphs of each attempt, in the order of the proof's attempts, or empty
     */
    void addProof(Proof proof, List<List<UsedGraph>> graphs) {
        // A later request that proves nothing must not hide what an earlier one did.
        proofs.merge(proof.endpoint(), new Tried(proof, graphs),
                (before, now) -> proof.attempts().isEmpty() ? before : now);
    }

    /** An entity graph on a repository method, as a replay used it. */
    record UsedGraph(String method, String entity, Set<String> paths) {
    }

    private record Tried(Proof proof, List<List<UsedGraph>> graphs) {
    }

    /**
     * A graph that broke a request. It is an annotation, so it would do that wherever the method is called.
     *
     * @param paths the ones to blame: its lists if it has any, since those change order, limits and row counts
     */
    private record Broken(String method, Set<String> paths, String endpoint, String what) {
    }

    void graphBroke(String method, Set<String> paths, String endpoint, String what) {
        if (broken.size() < MAX_KEYS) {
            broken.add(new Broken(method, Set.copyOf(paths), endpoint, what));
        }
    }

    /** What went wrong with a graph like this one and where, or null. */
    private String broke(String method, Set<String> paths) {
        return broken.stream().filter(b -> b.method().equals(method) && paths.containsAll(b.paths()))
                .map(b -> b.what() + " on " + b.endpoint()).sorted().findFirst().orElse(null);
    }

    /**
     * What the fixes did when requests with N+1 queries were replayed, by endpoint. Empty unless
     * {@code fetchwise.prove=true}.
     */
    public List<Proof> proofs() {
        return new TreeMap<>(proofs).values().stream().map(this::compared).toList();
    }

    /** The proof of one endpoint, without the fixes that a replay of another request turned down. */
    private Proof compared(Tried tried) {
        Proof p = tried.proof();
        if (tried.graphs().isEmpty()) {
            return p;
        }
        List<Proof.Attempt> attempts = new ArrayList<>();
        Map<Proof.Attempt, List<UsedGraph>> used = new IdentityHashMap<>();
        for (int i = 0; i < p.attempts().size(); i++) {
            Proof.Attempt a = p.attempts().get(i);
            if (a.rejected() == null) {
                String broke = tried.graphs().get(i).stream().map(g -> broke(g.method(), g.paths()))
                        .filter(Objects::nonNull).findFirst().orElse(null);
                a = broke == null ? a : new Proof.Attempt(a.changes(), a.run(), broke);
            }
            attempts.add(a);
            used.put(a, tried.graphs().get(i));
        }
        attempts.sort(Proof.BEST_FIRST);
        Proof.Attempt best = attempts.isEmpty() || attempts.get(0).rejected() != null ? null : attempts.get(0);
        List<String> careful = best == null ? List.of() : used.get(best).stream()
                .flatMap(g -> callersThatDontRead(g.method(), g.entity(), g.paths(), p.endpoint()).stream())
                .distinct().limit(5).toList();
        return new Proof(p.endpoint(), p.asItIs(), attempts, best, p.notTried(), careful, p.responseVaries(), p.problem());
    }

    /** Callers of this method, other than on this endpoint, that mostly leave one of the paths alone. */
    List<String> callersThatDontRead(String repositoryMethod, String entity, Set<String> paths, String endpoint) {
        return stats.entrySet().stream()
                .filter(e -> e.getKey().repositoryMethod().equals(repositoryMethod) && e.getKey().entity().equals(entity)
                        && paths.contains(e.getKey().path()) && !readable(e.getKey().endpoint()).equals(endpoint))
                .filter(e -> {
                    synchronized (e.getValue()) {
                        return 2 * e.getValue().used < e.getValue().calls;
                    }
                })
                .map(e -> {
                    String at = readable(e.getKey().endpoint());
                    return (at.equals("none") ? withoutLambda(e.getKey().calledFrom()) : at) + " calls "
                            + repositoryMethod + " too and doesn't read " + entity + "." + e.getKey().path()
                            + "; give it a method of its own";
                })
                .distinct().sorted().toList();
    }

    private static String withoutLine(String calledFrom) {
        return calledFrom.replaceFirst(":-?\\d+$", "");
    }

    /** Forgets everything, e.g. between two tests. */
    public void reset() {
        stats.clear();
        repeats.clear();
        proofs.clear();
        broken.clear();
    }

    private Finding finding(Key key, Stats s) {
        return new Finding(key.eager() ? Kind.EAGER_ASSOCIATION : Kind.LAZY_ASSOCIATION, key.repositoryMethod(), withoutLambda(key.calledFrom()), readable(key.endpoint()),
                key.entity() + "." + key.path(), s.calls, s.used, s.queries, s.avoidable,
                key.eager() ? suggestion(key) + "; or make it LAZY if most callers don't read it" : suggestion(key));
    }

    private static Finding finding(RepeatKey key, Stats s) {
        return new Finding(key.direct() != null ? Kind.REPEATED_SQL : s.varied ? Kind.QUERY_PER_VALUE : Kind.SAME_QUERY, key.repositoryMethod(), withoutLambda(key.calledFrom()),
                readable(key.endpoint()), null, s.calls, s.used, s.queries, s.avoidable, suggestion(key, s.varied));
    }

    /** {@code "OwnerService.lambda$names$0:12"} as {@code "OwnerService.names:12"}. */
    static String withoutLambda(String calledFrom) {
        return calledFrom.replaceAll("\\blambda\\$(\\w+)\\$\\d+", "$1");
    }

    /** {@code "GET /owners?"} without its empty parameter list; "none" if no controller was matched. */
    static String readable(String endpoint) {
        String e = endpoint.endsWith("?") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
        return e.endsWith(" ?") || e.contains(" ??") ? "none" : e;
    }

    /**
     * Since 7.4 Hibernate puts the limit of a query that joins a list into a subquery. Older versions fetch
     * every row and cut the page in memory. An unreadable version counts as old, which is the safe advice.
     */
    static boolean limitsJoinedListsInSql(String hibernateVersion) {
        Matcher m = Pattern.compile("(\\d{1,4})\\.(\\d{1,4})").matcher(hibernateVersion);
        if (!m.lookingAt()) {
            return false;
        }
        int major = Integer.parseInt(m.group(1));
        return major > 7 || major == 7 && Integer.parseInt(m.group(2)) >= 4;
    }

    /**
     * An entity graph joins the association into the query. That is wrong for two lists, which fail or
     * multiply rows, and for a list on a paged query before Hibernate 7.4. From 7.4 on it is still wrong
     * for a list inside an embeddable: the limit cuts the joined rows, so results go missing (seen in 7.4.15).
     */
    private String suggestion(Key key) {
        String broke = broke(key.repositoryMethod(), Set.of(key.path()));
        if (broke != null) {
            return "set spring.jpa.properties.hibernate.default_batch_fetch_size (a replay with an entity graph "
                    + broke + ")";
        }
        if (key.collections() > 1) {
            return "set spring.jpa.properties.hibernate.default_batch_fetch_size (an entity graph would join two"
                    + " collections and multiply the rows)";
        }
        if (key.collections() == 1 && key.paged() && !LIMITS_JOINED_LISTS_IN_SQL) {
            return "set spring.jpa.properties.hibernate.default_batch_fetch_size (before Hibernate 7.4 an entity"
                    + " graph would load every row and cut the page in memory)";
        }
        if (key.collections() == 1 && key.paged() && key.embedded()) {
            return "set spring.jpa.properties.hibernate.default_batch_fetch_size (this list is inside an embeddable,"
                    + " and with an entity graph Hibernate 7.4 leaves results out of the page)";
        }
        return "@EntityGraph(attributePaths = \"" + key.path() + "\") on " + key.repositoryMethod();
    }

    private static String suggestion(RepeatKey key, boolean varied) {
        if (key.direct() != null) {
            return key.direct().advice(varied);
        }
        if (!varied) {
            return "run it once and pass the result on, or cache it with @Cacheable";
        }
        String method = key.repositoryMethod().substring(key.repositoryMethod().indexOf('.') + 1);
        return method.equals("findById") || method.equals("existsById")
                ? "collect the ids and call findAllById(ids) once"
                : "ask for all the values in one query, such as: where x in :values";
    }

    @Override
    public String toString() {
        List<Finding> findings = findings();
        if (findings.isEmpty()) {
            return "fetchwise report: no N+1 queries seen";
        }
        String line = System.lineSeparator();
        String tried = proofs().stream().map(p -> line + p).collect(Collectors.joining());
        return "fetchwise report: " + findings.size()
                + (findings.size() == 1 ? " N+1 query pattern" : " N+1 query patterns")
                + line + numbered(findings) + (tried.isEmpty() ? "" : line + "Fixes tried on real requests:" + tried);
    }

    static String numbered(List<Finding> findings) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < findings.size(); i++) {
            out.append(i == 0 ? "" : System.lineSeparator()).append(i + 1).append(". ").append(findings.get(i));
        }
        return out.toString();
    }
}
