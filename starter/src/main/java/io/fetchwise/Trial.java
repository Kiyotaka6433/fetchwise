package io.fetchwise;

import jakarta.persistence.EntityGraph;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Subgraph;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.Session;
import org.springframework.data.jpa.repository.EntityGraph.EntityGraphType;

/**
 * Fixes switched on for one piece of work on this thread, as if the code had been changed: entity graphs
 * on repository methods, a batch size, and queries that run once instead of again and again.
 *
 * <p>A graph is set as the same hint on the same query as {@code @EntityGraph} sets it, so Hibernate runs
 * the SQL that the changed code would run.
 */
final class Trial {

    private static final ThreadLocal<Trial> CURRENT = new ThreadLocal<>();
    /** The graph for the repository call that is running, read by {@link TrialEntityManager}. */
    private static final ThreadLocal<Graph> GRAPH = new ThreadLocal<>();

    /** What {@code @EntityGraph(attributePaths = ...)} would name, for a query that returns {@code entity}. */
    record Graph(String entity, Set<String> paths) {

        EntityGraph<?> build(EntityManager em) {
            Class<?> type = type(em);
            EntityGraph<?> graph = em.createEntityGraph(type);
            Map<String, Subgraph<?>> parents = new HashMap<>();
            // Sorted, so that "books" comes before "books.editor".
            for (String path : new TreeSet<>(paths)) {
                Subgraph<?> parent = null;
                String[] steps = path.split("\\.");
                String at = "";
                for (int i = 0; i < steps.length; i++) {
                    at = at.isEmpty() ? steps[i] : at + "." + steps[i];
                    Subgraph<?> known = parents.get(at);
                    if (known == null) {
                        known = parent == null ? graph.addSubgraph(steps[i]) : parent.addSubgraph(steps[i]);
                        parents.put(at, known);
                    }
                    parent = known;
                }
            }
            return graph;
        }

        Class<?> type(EntityManager em) {
            return em.getMetamodel().getEntities().stream().filter(e -> e.getName().equals(entity)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("no entity named " + entity)).getJavaType();
        }

        static String hint() {
            return EntityGraphType.FETCH.getKey(); // the default of @EntityGraph
        }
    }

    private final Map<String, Graph> graphs;
    private final int batchSize;
    private final Set<String> once;
    private final Map<String, Map<List<Object>, Object>> results = new HashMap<>();
    private final CountDownLatch ended = new CountDownLatch(1);
    /** What ran on the thread of this trial. Read them after {@link #awaitEnd()}. */
    int statements;
    int entities;
    volatile boolean triedToWrite;

    /**
     * @param graphs    by repository method, such as {@code OwnerRepository.findById}
     * @param batchSize for {@code default_batch_fetch_size}, or 0 to leave it as it is
     * @param once      repository methods whose result is kept for calls with the same arguments
     */
    Trial(Map<String, Graph> graphs, int batchSize, Set<String> once) {
        this.graphs = new TreeMap<>(graphs);
        this.batchSize = batchSize;
        this.once = Set.copyOf(once);
    }

    static Trial current() {
        return CURRENT.get();
    }

    static Graph graph() {
        return GRAPH.get();
    }

    void run(Runnable work) {
        start();
        try {
            work.run();
        } finally {
            stop();
        }
    }

    void start() {
        CURRENT.set(this);
    }

    /** The client may have the whole response a moment before the server is done with the request. */
    boolean awaitEnd() throws InterruptedException {
        return ended.await(5, TimeUnit.SECONDS);
    }

    void end() {
        ended.countDown();
    }

    static void stop() {
        CURRENT.remove();
        GRAPH.remove();
    }

    /** @param em the entity manager of the current transaction or request, or null */
    void useBatchSize(EntityManager em) {
        if (batchSize > 0 && em != null) {
            em.unwrap(Session.class).setFetchBatchSize(batchSize);
        }
    }

    /** Runs one repository call with the fixes that concern it. */
    Object call(Class<?> repository, MethodInvocation invocation, EntityManager em) throws Throwable {
        String name = repository.getSimpleName() + "." + invocation.getMethod().getName();
        useBatchSize(em);
        if (!once.contains(name)) {
            return proceed(name, invocation);
        }
        List<Object> arguments = Arrays.asList(invocation.getArguments().clone());
        Map<List<Object>, Object> known = results.computeIfAbsent(name + invocation.getMethod().toGenericString(),
                n -> new IdentityHashMap<>());
        for (Map.Entry<List<Object>, Object> earlier : known.entrySet()) {
            if (RepeatedQueries.same(earlier.getKey(), arguments)) {
                return earlier.getValue();
            }
        }
        Object result = proceed(name, invocation);
        known.put(arguments, result);
        return result;
    }

    private Object proceed(String name, MethodInvocation invocation) throws Throwable {
        Graph outer = GRAPH.get();
        GRAPH.set(graphs.get(name));
        try {
            return invocation.proceed();
        } finally {
            GRAPH.set(outer);
        }
    }
}
