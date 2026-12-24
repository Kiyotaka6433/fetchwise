package io.fetchwise;

import io.fetchwise.FetchwiseReport.Key;
import io.fetchwise.FetchwiseReport.RepeatKey;
import io.fetchwise.FetchwiseReport.UsedGraph;
import io.fetchwise.Proof.Attempt;
import io.fetchwise.Proof.Run;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.PluralAttribute;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Replays a request that ran N+1 queries, as it is and with each fix switched on, and reports what the fixes
 * really do. The replays go to the application itself, so its filters, security and views take part.
 */
final class Prover {

    private static final Logger log = LoggerFactory.getLogger(Prover.class);

    static final int BATCH = 16;
    private static final String SAVES_NOTHING = "saves nothing";
    /** An endpoint is proven again only for a request that wastes at least this many times more queries. */
    private static final int WORSE = 2;
    private static final int PROOFS_PER_ENDPOINT = 3;
    private static final int MAX_ENDPOINTS = 500;
    /**
     * Lazy loading loads what the request reads and nothing else, so its entities are the ones needed. A fix
     * may load this share more, for the few owners whose association the request leaves alone.
     */
    private static final double SPARE_ENTITIES = 0.25;

    /** A request to send again. The headers have to be the same, or the user would not be signed in. */
    record Sample(String uri, Map<String, List<String>> headers, String host, int port) {

        /** The query string and the headers are the user's, so they never get into a log. */
        @Override
        public String toString() {
            return "Sample";
        }
    }

    record Response(int status, byte[] body) {

        boolean same(Response other) {
            return status == other.status && Arrays.equals(body, other.body);
        }
    }

    /** Sends the sample with one more header and returns when the response is complete. */
    interface Transport {
        Response send(Sample sample, String header, String value) throws Exception;
    }

    /** One change to the application, in words and as a trial can switch it on. */
    private record Change(String text, String method, Trial.Graph graph, int batchSize) {

        static Trial trial(List<Change> changes) {
            Map<String, Trial.Graph> graphs = new TreeMap<>();
            Set<String> once = new TreeSet<>();
            int batch = 0;
            for (Change c : changes) {
                if (c.graph != null) {
                    graphs.put(c.method, c.graph);
                } else if (c.batchSize > 0) {
                    batch = c.batchSize;
                } else {
                    once.add(c.method);
                }
            }
            return new Trial(graphs, batch, once);
        }
    }

    private record Result(Run run, Response response, String failure) {
    }

    private final FetchwiseReport report;
    private final EntityManagerFactory emf;
    private final int lazyBatchSize;
    private final Transport transport;
    private final Executor executor;
    private final String token = HexFormat.of().formatHex(randomBytes());
    /** The replay that is under way. There is only ever one per prover. */
    private final Map<String, Trial> running = new ConcurrentHashMap<>();
    private final Map<String, long[]> proven = new ConcurrentHashMap<>();
    private int number;

    /** @param lazyBatchSize Hibernate's batch size as the application has it, 1 for none */
    Prover(FetchwiseReport report, EntityManagerFactory emf, int lazyBatchSize, Transport transport, Executor executor) {
        this.report = report;
        this.emf = emf;
        this.lazyBatchSize = lazyBatchSize;
        this.transport = transport;
        this.executor = executor;
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    /** The trial that a request with this header is a replay for, or null if the header is not from here. */
    Trial trialFor(String header) {
        int dash = header.indexOf('-');
        if (dash < 0 || !MessageDigest.isEqual(header.substring(dash + 1).getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        return running.get(header.substring(0, dash));
    }

    /** Whether a proof of this request would say something new. */
    boolean wants(Watch watch) {
        if (watch.wrote || watch.avoidable() == 0 || watch.endpoint().equals("none")) {
            return false;
        }
        long[] seen = proven.get(watch.endpoint()); // the worst request so far, and how many were proven
        return seen == null ? proven.size() < MAX_ENDPOINTS
                : seen[1] < PROOFS_PER_ENDPOINT && watch.avoidable() >= WORSE * seen[0];
    }

    void offer(Sample sample, Watch watch) {
        synchronized (proven) {
            if (!wants(watch)) {
                return;
            }
            long[] seen = proven.computeIfAbsent(watch.endpoint(), e -> new long[2]);
            long[] before = seen.clone();
            seen[0] = watch.avoidable();
            seen[1]++;
            try {
                executor.execute(() -> prove(sample, watch));
            } catch (RejectedExecutionException busy) {
                System.arraycopy(before, 0, seen, 0, 2); // the next such request gets its chance
            }
        }
    }

    private void prove(Sample sample, Watch watch) {
        try {
            Proof proof = replay(sample, watch);
            log.info("N+1 fix tried: {}", proof);
        } catch (RuntimeException e) {
            log.warn("fetchwise could not replay {}", FetchwiseReport.readable(watch.endpoint()), e);
        }
    }

    private Proof replay(Sample sample, Watch watch) {
        String endpoint = FetchwiseReport.readable(watch.endpoint());
        List<String> notTried = watch.repeats.entrySet().stream()
                .filter(e -> e.getKey().direct() == null ? e.getValue() : e.getKey().direct() == DirectQuery.QUERY)
                .map(e -> e.getKey().repositoryMethod() + (e.getValue()
                        ? " runs once per value; that needs a different query" : " needs a change in the code around it"))
                .distinct().toList();
        List<List<Change>> plans = plans(watch);
        if (plans.isEmpty()) {
            return add(new Proof(endpoint, null, List.of(), null, notTried, List.of(), false, null), List.of());
        }
        Result before = send(sample, List.of());
        if (before.failure() != null) {
            return add(new Proof(endpoint, null, List.of(), null, notTried, List.of(), false, before.failure()), List.of());
        }
        if (2 * before.run().statements() < watch.statements) {
            return add(new Proof(endpoint, before.run(), List.of(), null, notTried, List.of(), false,
                    "the request no longer runs these queries, perhaps because a cache answers it now"), List.of());
        }
        Map<List<Change>, Result> results = new LinkedHashMap<>();
        for (List<Change> plan : plans) {
            results.put(plan, send(sample, plan));
        }
        for (List<Change> plan : withoutLists(plans, results, before)) {
            results.putIfAbsent(plan, send(sample, plan));
        }
        List<Change> best = best(results, before, true);
        if (best != null) {
            best = smallest(sample, best, results, before);
        }
        // The same request once more. If it does something else now, the data moved and no number above counts.
        Result after = send(sample, List.of());
        boolean varies = after.failure() == null && !after.response().same(before.response());
        String problem = after.failure() != null ? after.failure()
                : !after.run().equals(before.run())
                ? "the request did not run the same number of queries when it was repeated without a change" : null;
        if (varies) {
            best = best(results, before, false);
        }
        if (problem != null) {
            return add(new Proof(endpoint, before.run(), List.of(), null, notTried, List.of(), varies, problem), List.of());
        }
        List<Attempt> attempts = new ArrayList<>();
        List<List<UsedGraph>> graphs = new ArrayList<>();
        Map<Attempt, List<UsedGraph>> used = new IdentityHashMap<>();
        for (Map.Entry<List<Change>, Result> e : results.entrySet()) {
            String rejected = rejection(e.getValue(), before, !varies);
            Attempt attempt = new Attempt(e.getKey().stream().map(Change::text).toList(), e.getValue().run(), rejected);
            attempts.add(attempt);
            used.put(attempt, e.getKey().stream().filter(c -> c.graph() != null)
                    .map(c -> new UsedGraph(c.method(), c.graph().entity(), c.graph().paths())).toList());
            if (rejected != null && !rejected.equals(SAVES_NOTHING) && e.getValue().failure() == null) {
                blame(e.getKey(), endpoint, rejected);
            }
        }
        attempts.sort(Proof.BEST_FIRST);
        attempts.forEach(a -> graphs.add(used.get(a)));
        Attempt first = best == null ? null : attempts.get(0);
        return add(new Proof(endpoint, before.run(), attempts, first, notTried, List.of(), varies, null), graphs);
    }

    /** Adds the proof to the report and returns it as the report has it, compared with the other endpoints. */
    private Proof add(Proof proof, List<List<UsedGraph>> graphs) {
        report.addProof(proof, graphs);
        return report.proofs().stream().filter(p -> p.endpoint().equals(proof.endpoint())).findFirst().orElse(proof);
    }

    /** Remembers a graph that did harm, if nothing else that was switched on can have done it. */
    private void blame(List<Change> changes, String endpoint, String what) {
        List<Change> graphs = changes.stream().filter(c -> c.graph() != null).toList();
        if (graphs.size() == 1 && changes.stream().noneMatch(c -> c.batchSize() > 0)) {
            Trial.Graph graph = graphs.get(0).graph();
            Set<String> lists = pathsWithLists(graph);
            report.graphBroke(graphs.get(0).method(), lists.isEmpty() ? graph.paths() : lists, endpoint, what);
        }
    }

    private Set<String> pathsWithLists(Trial.Graph graph) {
        return graph.paths().stream().filter(p -> !lists(graph.entity(), p).isEmpty())
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * More to try where a plan with a graph did harm: the same plan with only the to-one associations in its
     * graphs. Joining those never multiplies rows.
     */
    private List<List<Change>> withoutLists(List<List<Change>> plans, Map<List<Change>, Result> results, Result before) {
        List<List<Change>> more = new ArrayList<>();
        for (List<Change> plan : plans) {
            String rejected = rejection(results.get(plan), before, true);
            if (rejected == null || rejected.equals(SAVES_NOTHING)) {
                continue;
            }
            List<Change> less = new ArrayList<>();
            for (Change c : plan) {
                Set<String> paths = c.graph() == null ? Set.of() : new TreeSet<>(c.graph().paths());
                if (c.graph() == null) {
                    less.add(c);
                } else if (paths.removeAll(pathsWithLists(c.graph())) && !paths.isEmpty()) {
                    less.add(graph(c.method(), c.graph().entity(), paths));
                } else if (!paths.isEmpty()) {
                    less.add(c);
                }
            }
            if (!less.isEmpty() && !plans.contains(less) && !more.contains(less)) {
                more.add(less);
            }
        }
        return more;
    }

    private static Change graph(String method, String entity, Set<String> paths) {
        return new Change("@EntityGraph(attributePaths = " + named(paths) + ") on " + method, method,
                new Trial.Graph(entity, paths), 0);
    }

    private Result send(Sample sample, List<Change> changes) {
        Trial trial = Change.trial(changes);
        String id = Integer.toString(number++);
        running.put(id, trial);
        try {
            Response response = transport.send(sample, ProofFilter.HEADER, id + "-" + token);
            if (!trial.awaitEnd()) {
                return new Result(null, null, "the replay did not reach the application");
            }
            return trial.triedToWrite ? wrote()
                    : new Result(new Run(trial.statements, trial.entities), response, null);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            // The class only: a message may hold values of the request.
            return trial.triedToWrite ? wrote()
                    : new Result(null, null, "the request failed with " + e.getClass().getSimpleName());
        } finally {
            running.remove(id);
        }
    }

    private static Result wrote() {
        return new Result(null, null, "the replay tried to write to the database and was stopped");
    }

    /**
     * What is different, or null. A fix that joins a list can bring its {@code @OrderBy} into the query, and
     * then the page has the same rows sorted by something else. The same bytes in another order show that.
     */
    static String difference(Response before, Response after) {
        if (after.status() != before.status()) {
            return "answers with status " + after.status();
        }
        if (after.same(before)) {
            return null;
        }
        byte[] a = before.body().clone();
        byte[] b = after.body().clone();
        Arrays.sort(a);
        Arrays.sort(b);
        return Arrays.equals(a, b) ? "returns the same content in a different order" : "changes the response";
    }

    /** Null if this result is a fix. */
    private static String rejection(Result result, Result before, boolean compare) {
        if (result.failure() != null) {
            return result.failure();
        }
        String difference = difference(before.response(), result.response());
        if (difference != null && (compare || result.response().status() != before.response().status())) {
            return difference;
        }
        int needed = before.run().entities();
        if (result.run().entities() > needed * (1 + SPARE_ENTITIES)) {
            return "loads " + result.run().entities() + " entities where the request needs " + needed;
        }
        return result.run().statements() >= before.run().statements() ? SAVES_NOTHING : null;
    }

    /** The fewest queries, then the fewest changes, then the fewest entities. */
    private static List<Change> best(Map<List<Change>, Result> results, Result before, boolean compare) {
        return results.entrySet().stream().filter(e -> rejection(e.getValue(), before, compare) == null)
                .min(Comparator.comparingInt((Map.Entry<List<Change>, Result> e) -> e.getValue().run().statements())
                        .thenComparingInt(e -> e.getKey().size())
                        .thenComparingInt(e -> e.getValue().run().entities()))
                .map(Map.Entry::getKey).orElse(null);
    }

    /** Leaves out one change after the other and keeps it out if the request runs no more queries without it. */
    private List<Change> smallest(Sample sample, List<Change> best, Map<List<Change>, Result> results, Result before) {
        List<Change> kept = best;
        for (Change change : best) {
            if (kept.size() == 1) {
                break;
            }
            List<Change> without = kept.stream().filter(c -> c != change).toList();
            Result result = results.computeIfAbsent(without, plan -> send(sample, plan));
            if (rejection(result, before, true) == null
                    && result.run().statements() <= results.get(kept).run().statements()) {
                kept = without;
            }
        }
        return kept;
    }

    /** What to try: the graphs, a batch size, and both. A query to run once belongs to each of them. */
    private List<List<Change>> plans(Watch watch) {
        List<Change> once = watch.repeats.entrySet().stream().filter(e -> !e.getValue() && e.getKey().direct() == null)
                .map(e -> e.getKey().repositoryMethod()).distinct()
                .map(m -> new Change("run " + m + " once and pass the result on", m, null, 0)).toList();
        List<Change> graphs = graphs(watch);
        List<Change> batch = watch.associations.isEmpty() && watch.repeats.keySet().stream()
                .noneMatch(k -> k.direct() != null && k.direct() != DirectQuery.QUERY) || lazyBatchSize > 1 ? List.of()
                : List.of(new Change("spring.jpa.properties.hibernate.default_batch_fetch_size=" + BATCH, null, null, BATCH));
        List<List<Change>> plans = new ArrayList<>();
        for (List<Change> plan : List.of(graphs, batch, joined(graphs, batch))) {
            List<Change> whole = joined(plan, once);
            if (!whole.isEmpty() && !plans.contains(whole)) {
                plans.add(whole);
            }
        }
        return plans;
    }

    private static List<Change> joined(List<Change> a, List<Change> b) {
        List<Change> both = new ArrayList<>(a);
        both.addAll(b);
        return both;
    }

    /**
     * One graph per repository method, since a method can have only one {@code @EntityGraph}. It gets the most
     * wasteful association first, and then every other one that doesn't join a second list.
     */
    private List<Change> graphs(Watch watch) {
        Map<String, List<Key>> byMethod = new LinkedHashMap<>();
        watch.associations.entrySet().stream()
                .sorted(Map.Entry.<Key, Long>comparingByValue().reversed())
                .forEach(e -> byMethod.computeIfAbsent(e.getKey().repositoryMethod(), m -> new ArrayList<>()).add(e.getKey()));
        List<Change> changes = new ArrayList<>();
        byMethod.forEach((method, keys) -> {
            String entity = keys.get(0).entity();
            Set<String> lists = new TreeSet<>();
            Set<String> paths = new TreeSet<>();
            for (Key key : keys) {
                Set<String> joined = new TreeSet<>(lists);
                joined.addAll(lists(entity, key.path()));
                if (key.entity().equals(entity) && joined.size() <= 1) {
                    lists.addAll(joined);
                    paths.add(key.path());
                }
            }
            if (!paths.isEmpty()) {
                changes.add(graph(method, entity, paths));
            }
        });
        return changes;
    }

    private static String named(Set<String> paths) {
        String names = paths.stream().map(p -> "\"" + p + "\"").collect(Collectors.joining(", "));
        return paths.size() == 1 ? names : "{" + names + "}";
    }

    /** The collections that this path goes through, as paths. */
    private Set<String> lists(String entity, String path) {
        Set<String> lists = new TreeSet<>();
        ManagedType<?> type = emf.getMetamodel().getEntities().stream()
                .filter(e -> e.getName().equals(entity)).findFirst().orElse(null);
        String at = "";
        for (String step : path.split("\\.")) {
            if (type == null) {
                break;
            }
            at = at.isEmpty() ? step : at + "." + step;
            Attribute<?, ?> attribute = type.getAttribute(step);
            Class<?> next = attribute.getJavaType();
            if (attribute instanceof PluralAttribute<?, ?, ?> plural) {
                lists.add(at);
                next = plural.getElementType().getJavaType();
            }
            type = managed(next);
        }
        return lists;
    }

    private ManagedType<?> managed(Class<?> type) {
        for (EntityType<?> e : emf.getMetamodel().getEntities()) {
            if (e.getJavaType() == type) {
                return e;
            }
        }
        return emf.getMetamodel().getEmbeddables().stream().filter(e -> e.getJavaType() == type).findFirst().orElse(null);
    }
}
