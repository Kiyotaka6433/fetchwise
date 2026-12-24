package io.fetchwise;

import io.fetchwise.FetchwiseProperties.Mode;
import io.fetchwise.SessionTracker.CallRecord;
import io.fetchwise.SessionTracker.Pending;
import io.fetchwise.context.CallContext;
import io.fetchwise.context.ContextResolver;
import io.fetchwise.model.AssociationPath;
import io.fetchwise.model.EntityModel;
import io.fetchwise.model.Prefetcher;
import io.fetchwise.predict.DecisionRule;
import io.fetchwise.predict.FanoutStats;
import io.fetchwise.predict.Predictor;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.proxy.HibernateProxy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Pageable;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Wraps every Spring Data repository method. After the real query returns, it decides per
 * candidate path whether to prefetch, runs the prefetches, and hands the paths it left lazy to the
 * {@link SessionTracker} for labelling.
 */
public final class RepositoryCallInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RepositoryCallInterceptor.class);

    private final EntityManagerFactory emf;
    private final FetchwiseProperties properties;
    private final EntityModel model;
    private final Prefetcher prefetcher;
    private final Predictor predictor;
    private final DecisionRule rule;
    private final ContextResolver resolver;
    private final SessionTracker tracker;
    private final FetchwiseMetrics metrics;
    /** Null outside OBSERVE mode. */
    private final RepeatedQueries repeated;
    /** Null outside OBSERVE mode. */
    private final EagerLoads eager;
    private final Set<String> staticPaths;
    private final Random seeded;
    private final FanoutStats fanout = new FanoutStats();

    public RepositoryCallInterceptor(EntityManagerFactory emf, FetchwiseProperties properties, EntityModel model,
                                     Prefetcher prefetcher, Predictor predictor, DecisionRule rule,
                                     ContextResolver resolver, FetchwiseMetrics metrics, FetchwiseReport report) {
        this.emf = emf;
        this.properties = properties;
        this.model = model;
        this.prefetcher = prefetcher;
        this.predictor = predictor;
        this.rule = rule;
        this.resolver = resolver;
        this.metrics = metrics;
        boolean observe = properties.getMode() == Mode.OBSERVE;
        int announceAt = observe ? properties.getMinObservations() : 0;
        this.tracker = new SessionTracker(predictor, metrics, fanout, report, rule.lazyBatchSize(), announceAt);
        this.repeated = observe ? new RepeatedQueries(resolver, report, metrics, announceAt,
                emf.getMetamodel().getManagedTypes().stream().map(t -> t.getJavaType().getName())
                        .collect(Collectors.toUnmodifiableSet())) : null;
        if (observe && emf.unwrap(SessionFactoryImplementor.class).getSessionFactoryOptions()
                .getStatementInspector() instanceof TrialInspector inspector) {
            inspector.listen(sql -> {
                EntityManager em = boundEntityManager();
                repeated.statement(em == null ? null : em.unwrap(Session.class), sql);
            }, trial -> trial.useBatchSize(boundEntityManager()));
        }
        this.eager = observe ? new EagerLoads(model, resolver, report, rule.lazyBatchSize(), announceAt) : null;
        this.staticPaths = Set.copyOf(properties.getStaticPaths());
        this.seeded = properties.getSeed() != 0 ? new Random(properties.getSeed()) : null;
    }

    /** The advice for one repository. */
    MethodInterceptor forRepository(Class<?> repository) {
        return invocation -> invoke(repository, invocation);
    }

    private Object invoke(Class<?> repository, MethodInvocation invocation) throws Throwable {
        if (properties.getMode() == Mode.OFF) {
            return invocation.proceed();
        }
        // Checked before the call: only a session that outlives this call can lazy-load later.
        EntityManager em = boundEntityManager();
        Trial trial = Trial.current();
        if (trial != null) {
            return trial.call(repository, invocation, em); // and nothing of it goes into the report
        }
        if (em == null) {
            metrics.skippedNoSession.incrementAndGet();
            if (repeated == null) {
                return invocation.proceed();
            }
            int before = StatementCounter.onThisThread();
            Object result = repeated.withoutSession(repository, invocation);
            checkEager(repository, invocation.getMethod(), result, StatementCounter.onThisThread() - before);
            return result;
        }
        RepeatedQueries.Open queries = null;
        int ranBefore = 0;
        if (repeated != null) {
            long before = System.nanoTime();
            try {
                queries = repeated.before(em.unwrap(Session.class), invocation.getMethod());
                ranBefore = queries == null ? 0 : queries.statements();
            } catch (RuntimeException e) {
                metrics.errors.incrementAndGet();
                log.warn("fetchwise could not watch a call for repeated queries", e);
            }
            metrics.overheadNanos.addAndGet(System.nanoTime() - before);
        }
        Object result = invocation.proceed();
        long start = System.nanoTime();
        long prefetchTime = 0;
        try {
            if (queries != null && queries.statements() > ranBefore) {
                repeated.add(queries, repository, invocation.getMethod(), invocation.getArguments());
            }
            List<Object> roots = roots(result);
            if (queries != null && !roots.isEmpty()) {
                checkEager(repository, invocation.getMethod(), result, queries.statements() - ranBefore, roots);
            }
            if (roots.isEmpty()) {
                return result;
            }
            Class<?> rootClass = Hibernate.getClass(roots.get(0));
            List<AssociationPath> paths = model.pathsFor(rootClass);
            if (paths.isEmpty()) {
                return result;
            }
            String rootName = model.entityName(rootClass).orElse(rootClass.getSimpleName());
            roots.removeIf(r -> Hibernate.getClass(r) != rootClass);
            metrics.trackedCalls.incrementAndGet();

            CallContext context = resolver.resolve(repository, invocation.getMethod(), roots.size());
            boolean explore = properties.getMode() != Mode.STATIC && nextDouble() < properties.getExploration();
            if (explore) {
                metrics.exploreCalls.incrementAndGet();
            }
            CallRecord record = new CallRecord(context, List.copyOf(roots), rootName,
                    isPaged(invocation.getMethod()));

            // Paths come parent-first, so a depth-2 decision sees what its parent's prefetch loaded.
            Map<AssociationPath, Pending> leftLazy = new HashMap<>();
            for (AssociationPath path : paths) {
                List<Object> owners = path.owners(roots);
                List<Object> pending = new ArrayList<>();
                for (Object owner : owners) {
                    if (!path.isLoadedOn(owner)) {
                        pending.add(owner);
                    }
                }
                if (path.depth() > 1 && path.parent().parent() == null && !owners.isEmpty()) {
                    fanout.record(context, path.path(), path.lazyLoads(owners));
                }
                if (pending.isEmpty() && !owners.isEmpty()) {
                    continue; // already loaded by the query or an EAGER mapping: nothing to decide
                }
                Pending lazyParent = path.parent() == null ? null : leftLazy.get(path.parent());
                if (owners.isEmpty() && lazyParent != null && path.parent().parent() == null) {
                    // The parent was left lazy, so this path has no owners yet. Prefetching the parent
                    // and this path in one query can still pay off, valued with the fan-out seen before.
                    if (decideChain(context, rootName, path, path.parent().lazyLoads(lazyParent.owners()))) {
                        long t = System.nanoTime();
                        if (explore) {
                            // The parent is loaded in full, so that one of the path's own owners can be held back.
                            int statements = prefetcher.prefetch(em, path.parent(), roots);
                            tracker.markPrefetched(em.unwrap(Session.class), path.parent(), roots);
                            record.pending.removeIf(p -> p == lazyParent);
                            leftLazy.remove(path.parent());
                            List<Object> children = path.owners(roots);
                            fanout.record(context, path.path(), path.lazyLoads(children));
                            children.removeIf(path::isLoadedOn);
                            statements += prefetchAllButOne(em, path, children, record);
                            prefetchTime += System.nanoTime() - t;
                            metrics.prefetchedPaths.incrementAndGet();
                            metrics.prefetchStatements.addAndGet(statements);
                            continue;
                        }
                        int statements = prefetcher.prefetchChain(em, path, roots);
                        prefetchTime += System.nanoTime() - t;
                        Session session = em.unwrap(Session.class);
                        tracker.markPrefetched(session, path.parent(), roots);
                        tracker.markPrefetched(session, path, path.owners(roots));
                        record.pending.removeIf(p -> p == lazyParent); // identity: entity equals may be unsafe
                        leftLazy.remove(path.parent());
                        if (log.isDebugEnabled()) {
                            log.debug("prefetched {}.{} with its parent for {} roots at {} ({} statements)",
                                    rootName, path, roots.size(), context.callSite(), statements);
                        }
                        metrics.prefetchedPaths.incrementAndGet();
                        metrics.prefetchStatements.addAndGet(statements);
                        continue;
                    }
                }
                if (log.isTraceEnabled()) {
                    log.trace("candidate {}.{} at {} [{}] owners={} pending={} lazyParent={}", rootName, path,
                            context.callSite(), context.endpoint(), owners.size(), pending.size(), lazyParent != null);
                }
                if (!pending.isEmpty() && decide(context, rootName, path, path.lazyLoads(pending))) {
                    long t = System.nanoTime();
                    int statements;
                    if (explore) {
                        statements = prefetchAllButOne(em, path, pending, record);
                    } else {
                        statements = prefetcher.prefetch(em, path, roots);
                        tracker.markPrefetched(em.unwrap(Session.class), path, pending);
                    }
                    prefetchTime += System.nanoTime() - t;
                    if (log.isDebugEnabled()) {
                        log.debug("prefetched {}.{} for {} owners at {} ({} statements)",
                                rootName, path, pending.size(), context.callSite(), statements);
                    }
                    metrics.prefetchedPaths.incrementAndGet();
                    metrics.prefetchStatements.addAndGet(statements);
                } else if (properties.getMode() != Mode.STATIC) {
                    Pending left = new Pending(path, pending);
                    record.pending.add(left);
                    leftLazy.put(path, left);
                } else if (!pending.isEmpty()) {
                    leftLazy.put(path, new Pending(path, pending));
                }
            }
            if (!record.pending.isEmpty()) {
                tracker.add(em.unwrap(Session.class), record);
            }
        } catch (RuntimeException e) {
            metrics.errors.incrementAndGet();
            log.warn("fetchwise skipped a call after an error; the query result is unchanged", e);
        } finally {
            metrics.prefetchNanos.addAndGet(prefetchTime);
            metrics.overheadNanos.addAndGet(System.nanoTime() - start - prefetchTime);
        }
        return result;
    }

    /**
     * Prefetches a path for every owner but one, picked at random, and records that one as left lazy.
     * Whether the application then loads it tells whether the path is still used, at the price of one
     * query. Skipping the whole prefetch would tell the same and cost the N+1 all over again.
     *
     * <p>Owners that share a to-one target share its proxy, so they are held back together.
     */
    private int prefetchAllButOne(EntityManager em, AssociationPath path, List<Object> owners, CallRecord record) {
        if (owners.isEmpty()) {
            return 0;
        }
        Object one = owners.get((int) (nextDouble() * owners.size()));
        Object target = path.isCollection() ? AssociationPath.UNREACHABLE : path.read(one);
        List<Object> held = new ArrayList<>();
        List<Object> rest = new ArrayList<>();
        for (Object owner : owners) {
            boolean shared = target != AssociationPath.UNREACHABLE && path.read(owner) == target;
            (owner == one || shared ? held : rest).add(owner);
        }
        int statements = prefetcher.prefetchOwners(em, path, rest);
        tracker.markPrefetched(em.unwrap(Session.class), path, rest);
        record.pending.add(new Pending(path, held));
        return statements;
    }

    /** In OBSERVE mode, reports the EAGER associations that the call loaded one piece at a time. */
    private void checkEager(Class<?> repository, Method method, Object result, int statements) {
        if (statements > 1 && !method.isDefault() && !RepeatedQueries.writes(method)) {
            long start = System.nanoTime();
            try {
                checkEager(repository, method, result, statements, roots(result));
            } catch (RuntimeException e) {
                metrics.errors.incrementAndGet();
                log.warn("fetchwise could not check a call for EAGER loads", e);
            }
            metrics.overheadNanos.addAndGet(System.nanoTime() - start);
        }
    }

    private void checkEager(Class<?> repository, Method method, Object result, int statements, List<Object> roots) {
        if (statements <= 1 || roots.isEmpty()) {
            return;
        }
        Class<?> rootClass = Hibernate.getClass(roots.get(0));
        List<Object> sameClass = new ArrayList<>(roots);
        sameClass.removeIf(r -> Hibernate.getClass(r) != rootClass);
        eager.check(repository, method, result, sameClass, statements);
    }

    private boolean decide(CallContext context, String rootName, AssociationPath path, int lazyLoads) {
        return switch (properties.getMode()) {
            case OFF, OBSERVE -> false;
            case STATIC -> staticPaths.contains(rootName + "." + path.path());
            case COUNTING, COUNTING_ENDPOINT, LEARNED -> {
                long labels = predictor.observations(context, path.path());
                yield labels >= properties.getMinObservations() && rule.shouldPrefetch(
                        rule.lowerBound(predictor.probability(context, path.path()), labels), lazyLoads);
            }
        };
    }

    private boolean decideChain(CallContext context, String rootName, AssociationPath path, int parentLoads) {
        return switch (properties.getMode()) {
            case OFF, OBSERVE -> false;
            case STATIC -> staticPaths.contains(rootName + "." + path.path());
            case COUNTING, COUNTING_ENDPOINT, LEARNED -> {
                double childLoads = fanout.mean(context, path.path());
                long labels = predictor.observations(context, path.path());
                yield childLoads > 0
                        && labels >= properties.getMinObservations()
                        && rule.shouldPrefetchChain(rule.lowerBound(predictor.probability(context, path.path()),
                        labels), parentLoads, childLoads, Prefetcher.chainStatements(path));
            }
        };
    }

    private static boolean isPaged(Method method) {
        for (Class<?> type : method.getParameterTypes()) {
            if (Pageable.class.isAssignableFrom(type)) {
                return true;
            }
        }
        return false;
    }

    private EntityManager boundEntityManager() {
        if (TransactionSynchronizationManager.getResource(emf) instanceof EntityManagerHolder holder) {
            return holder.getEntityManager();
        }
        return null;
    }

    private double nextDouble() {
        if (seeded != null) {
            synchronized (seeded) {
                return seeded.nextDouble();
            }
        }
        return ThreadLocalRandom.current().nextDouble();
    }

    /** Initialized entities in a repository result: an entity, Optional, or any Iterable (List, Page, Slice). */
    private List<Object> roots(Object result) {
        List<Object> roots = new ArrayList<>();
        if (result instanceof Optional<?> optional) {
            result = optional.orElse(null);
        }
        if (result instanceof Iterable<?> iterable) {
            for (Object o : iterable) {
                addIfEntity(o, roots);
            }
        } else if (result != null) {
            addIfEntity(result, roots);
        }
        return roots;
    }

    private void addIfEntity(Object o, List<Object> roots) {
        if (o == null || (o instanceof HibernateProxy p && p.getHibernateLazyInitializer().isUninitialized())) {
            return;
        }
        if (model.entityName(Hibernate.getClass(o)).isPresent()) {
            roots.add(o);
        }
    }

    /** The batch size of the application's lazy loads, 1 for none. */
    int lazyBatchSize() {
        return rule.lazyBatchSize();
    }

    /** Sessions and requests that are still running, so the report may not be complete. */
    int unfinished() {
        return tracker.openSessions() + (repeated == null ? 0 : repeated.unfinished());
    }
}
