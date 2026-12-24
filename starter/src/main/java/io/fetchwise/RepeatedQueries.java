package io.fetchwise;

import io.fetchwise.FetchwiseReport.Finding;
import io.fetchwise.context.ContextResolver;
import io.fetchwise.context.ContextResolver.Caller;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.Session;
import org.hibernate.SessionEventListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.Modifying;

/**
 * Finds the N+1 that no association shows: a line of the application that calls a repository method
 * again and again in one transaction or request. Used in OBSERVE mode only.
 *
 * <p>SQL that the application runs without a repository is counted by its text, since there is no method
 * and no argument to go by.
 *
 * <p>Only calls that ran SQL count, so a {@code findById} answered by the persistence context, or a
 * query answered by a cache, is not a repeat. Calls are counted per HTTP request when there is one,
 * over all its sessions, and per Hibernate session otherwise. A call with neither has nothing to be
 * counted in and is left out.
 */
final class RepeatedQueries {

    private static final Logger log = LoggerFactory.getLogger(RepeatedQueries.class);

    /** Fewer calls than this from one line are not called a loop. */
    static final int REPEATS = 3;

    /** Reading one result page by page is not a loop to fix, and a statement's values are not known here. */
    private static final Pattern OFFSET = Pattern.compile("\\boffset\\b", Pattern.CASE_INSENSITIVE);
    private static final String REQUEST_ATTRIBUTE = RepeatedQueries.class.getName();
    private static final List<String> WRITES =
            List.of("save", "delete", "remove", "insert", "update", "merge", "persist", "flush");

    private final ContextResolver resolver;
    private final FetchwiseReport report;
    private final FetchwiseMetrics metrics;
    private final int announceAt;
    private final Map<Session, Open> open = new IdentityHashMap<>();
    private final AtomicInteger openRequests = new AtomicInteger();

    RepeatedQueries(ContextResolver resolver, FetchwiseReport report, FetchwiseMetrics metrics, int announceAt) {
        this.resolver = resolver;
        this.report = report;
        this.metrics = metrics;
        this.announceAt = announceAt;
    }

    /**
     * Call before the repository method runs. Returns null for a method that writes, and for a default
     * method, whose own repository calls are counted instead.
     */
    Open before(Session session, Method method) {
        if (method.isDefault() || writes(method)) {
            return null;
        }
        return opened(session);
    }

    private Open opened(Session session) {
        Open state;
        boolean first;
        synchronized (open) {
            state = open.get(session);
            first = state == null;
            if (first) {
                state = new Open(session);
                open.put(session, state);
            }
        }
        if (first) {
            session.addEventListeners(state);
        }
        return state;
    }

    /** Runs a call that has no session around it. It opens its own, so its statements are counted by thread. */
    Object withoutSession(Class<?> repository, MethodInvocation invocation) throws Throwable {
        int before = StatementCounter.onThisThread();
        Object result = invocation.proceed();
        if (StatementCounter.onThisThread() > before) {
            long start = System.nanoTime();
            try {
                Method method = invocation.getMethod();
                if (!method.isDefault() && !writes(method)) {
                    add(null, repository, method, invocation.getArguments());
                }
            } catch (RuntimeException e) {
                metrics.errors.incrementAndGet();
                log.warn("fetchwise could not watch a call for repeated queries", e);
            } finally {
                metrics.overheadNanos.addAndGet(System.nanoTime() - start);
            }
        }
        return result;
    }

    /**
     * Call after a repository method returned, if it ran at least one statement.
     *
     * @param session from {@link #before}, or null if no session was open around the call
     */
    void add(Open session, Class<?> repository, Method method, Object[] arguments) {
        Group group = requestGroup();
        if (group == null && session != null) {
            group = session.group;
        }
        if (group != null) {
            group.add(resolver.caller(), repository, method, arguments);
        }
    }

    /** The calls of the current request, or null outside one. */
    private Group requestGroup() {
        return resolver.perRequest(REQUEST_ATTRIBUTE, () -> {
            openRequests.incrementAndGet();
            return new Group();
        }, g -> {
            openRequests.decrementAndGet();
            g.report();
        });
    }

    /**
     * Call before Hibernate runs a statement that reads. Does nothing if a repository method runs it.
     *
     * @param bound the session of the current transaction, or null
     */
    void statement(Session bound, String sql) {
        long start = System.nanoTime();
        try {
            DirectQuery.Reason reason = new DirectQuery.Reason();
            Caller caller = resolver.callerUnless(RepositoryCallInterceptor.class, reason::look);
            DirectQuery kind = reason.kind();
            if (caller == null || kind == null || kind == DirectQuery.QUERY && caller.frames().isEmpty()
                    || OFFSET.matcher(sql).find()) {
                return;
            }
            Group group = requestGroup();
            if (group == null && bound != null) {
                group = opened(bound).group;
            }
            if (group != null) {
                group.add(caller, kind, sql);
            }
        } catch (RuntimeException e) {
            metrics.errors.incrementAndGet();
            log.warn("fetchwise could not watch a statement for repeated queries", e);
        } finally {
            metrics.overheadNanos.addAndGet(System.nanoTime() - start);
        }
    }

    static boolean writes(Method method) {
        return WRITES.stream().anyMatch(method.getName()::startsWith)
                || AnnotatedElementUtils.hasAnnotation(method, Modifying.class);
    }

    /** Sessions and requests whose calls are not in the report yet. */
    int unfinished() {
        synchronized (open) {
            return open.size() + openRequests.get();
        }
    }

    /** One line of the application calling one repository method, in one request. */
    private record Site(String repositoryMethod, String frame, String endpoint, Request request) {
    }

    /** The current request, compared by identity: a container may reuse or wrap it. */
    private record Request(Object attributes) {
        @Override public boolean equals(Object o) { return o instanceof Request r && r.attributes == attributes; }
        @Override public int hashCode() { return System.identityHashCode(attributes); }
    }

    /** One line of the application causing one statement without a repository, in one request. */
    private record DirectSite(DirectQuery kind, String sql, String frame, String endpoint, Request request) {
    }

    private static final class Calls {
        final Object[] first;
        /** Queries per chain of callers. A helper called once from each of three places is no loop. */
        final Map<List<String>, Integer> byCallers = new HashMap<>();
        int queries;
        boolean valuesDiffer;
        boolean pagesDiffer;

        Calls(Object[] first) {
            this.first = first;
        }

        void add(Object[] arguments, List<String> callers) {
            queries++;
            byCallers.merge(callers, 1, Integer::sum);
            for (int i = 0; i < first.length && i < arguments.length; i++) {
                if (!same(first[i], arguments[i])) {
                    if (selectsAPage(first[i]) || selectsAPage(arguments[i])) {
                        pagesDiffer = true;
                    } else {
                        valuesDiffer = true;
                    }
                }
            }
        }

        /** Queries that one loop ran, or 0. Reading one result page by page is not a loop to fix. */
        int repeated() {
            int loop = !valuesDiffer ? (pagesDiffer ? 0 : queries)
                    : byCallers.values().stream().filter(n -> n >= REPEATS).mapToInt(n -> n).sum();
            return loop >= REPEATS ? loop : 0;
        }
    }

    private static boolean selectsAPage(Object argument) {
        return argument instanceof Pageable || argument instanceof Limit || argument instanceof ScrollPosition;
    }

    /**
     * Whether two arguments ask for the same thing. {@code equals} runs only on values of the JDK and of
     * Spring Data: an entity's own may load associations, and a collection's calls its elements'.
     */
    static boolean same(Object a, Object b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || a.getClass() != b.getClass()) {
            return false;
        }
        if (a instanceof Object[] x && b instanceof Object[] y) {
            return same(Arrays.asList(x), Arrays.asList(y));
        }
        if (a instanceof Collection<?> x && b instanceof Collection<?> y) {
            if (x.size() != y.size()) {
                return false;
            }
            if (x instanceof Set) {
                return x.stream().allMatch(RepeatedQueries::isValue) && x.equals(y);
            }
            var other = y.iterator();
            for (Object o : x) {
                if (!other.hasNext() || !same(o, other.next())) {
                    return false;
                }
            }
            return true;
        }
        return isValue(a) && a.equals(b);
    }

    private static boolean isValue(Object o) {
        return o instanceof Enum || o instanceof Sort || selectsAPage(o)
                || o != null && o.getClass().getName().startsWith("java.")
                && !(o instanceof Map || o instanceof Collection || o instanceof Optional);
    }

    /** The calls of one request, or of one session outside a request. Several threads may serve a request. */
    private final class Group {
        private final Map<Site, Calls> calls = new HashMap<>();
        /** How often each statement ran, per chain of callers. */
        private final Map<DirectSite, Map<List<String>, Integer>> direct = new HashMap<>();

        synchronized void add(Caller caller, Class<?> repository, Method method, Object[] arguments) {
            List<String> frames = caller.frames();
            Site site = new Site(repository.getSimpleName() + "." + method.getName(),
                    frames.isEmpty() ? "?" : frames.get(0), caller.endpoint(), new Request(caller.request()));
            // Cloned: the caller may reuse a varargs array.
            calls.computeIfAbsent(site, s -> new Calls(arguments.clone())).add(arguments, frames);
        }

        synchronized void add(Caller caller, DirectQuery kind, String sql) {
            List<String> frames = caller.frames();
            direct.computeIfAbsent(new DirectSite(kind, sql, frames.isEmpty() ? "?" : frames.get(0), caller.endpoint(),
                    new Request(caller.request())), s -> new HashMap<>()).merge(frames, 1, Integer::sum);
        }

        private void reportDirect(DirectSite site, Map<List<String>, Integer> byCallers) {
            // Entities that came from a repository have their lazy loads reported by association.
            if (site.kind() == DirectQuery.LAZY && !calls.isEmpty()) {
                return;
            }
            int loop = byCallers.values().stream().filter(n -> n >= REPEATS).mapToInt(n -> n).sum();
            announce(report.addRepeats(new FetchwiseReport.RepeatKey(site.kind().describe(site.sql()), site.frame(),
                    site.endpoint(), site.kind()), loop, site.sql().contains("?"), announceAt));
        }

        private void announce(Finding found) {
            if (found != null) {
                log.info("N+1 queries: {}", found);
            }
        }

        synchronized void report() {
            long start = System.nanoTime();
            try {
                calls.forEach((site, c) -> announce(report.addRepeats(new FetchwiseReport.RepeatKey(
                        site.repositoryMethod(), site.frame(), site.endpoint()), c.repeated(), c.valuesDiffer, announceAt)));
                direct.forEach(this::reportDirect);
            } catch (RuntimeException e) {
                metrics.errors.incrementAndGet();
                log.warn("fetchwise could not report repeated queries", e);
            } finally {
                metrics.overheadNanos.addAndGet(System.nanoTime() - start);
            }
        }
    }

    /** Watches one session. */
    final class Open implements SessionEventListener {
        private final Session session;
        private final Group group = new Group();
        private int statements;

        Open(Session session) {
            this.session = session;
        }

        /** Statements this session has run since fetchwise first saw it. */
        int statements() {
            return statements;
        }

        @Override
        public void jdbcExecuteStatementEnd() {
            statements++;
        }

        @Override
        public void end() {
            synchronized (open) {
                open.remove(session);
            }
            group.report();
        }
    }
}
