package io.fetchwise;

import io.fetchwise.FetchwiseReport.Finding;
import io.fetchwise.context.CallContext;
import io.fetchwise.context.ContextResolver;
import io.fetchwise.model.AssociationPath;
import io.fetchwise.model.EntityModel;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.Hibernate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * Finds the N+1 that EAGER mappings cause inside a repository call. Hibernate loads an EAGER association
 * while the call runs, and for a query (not a find by id) it does so with one more query per entity or
 * batch, so nothing is left lazy for the rest of fetchwise to see. Used in OBSERVE mode only.
 *
 * <p>The statements the call ran beyond its own query are counted, and shared out over the root
 * entity's EAGER paths, parent first, each taking at most the queries its loaded entities can explain.
 * A path joined into the query, or found in the persistence context, explains none.
 */
final class EagerLoads {

    private static final Logger log = LoggerFactory.getLogger(EagerLoads.class);

    private final EntityModel model;
    private final ContextResolver resolver;
    private final FetchwiseReport report;
    private final int batchSize;
    private final int announceAt;

    EagerLoads(EntityModel model, ContextResolver resolver, FetchwiseReport report, int batchSize, int announceAt) {
        this.model = model;
        this.resolver = resolver;
        this.report = report;
        this.batchSize = Math.max(1, batchSize);
        this.announceAt = announceAt;
    }

    /**
     * @param roots      the initialized entities of the result, all of one class
     * @param statements the statements the call ran
     */
    void check(Class<?> repository, Method method, Object result, List<Object> roots, int statements) {
        if (roots.isEmpty()) {
            return;
        }
        Class<?> rootClass = Hibernate.getClass(roots.get(0));
        List<AssociationPath> eager = new ArrayList<>();
        for (AssociationPath path : model.pathsFor(rootClass)) {
            if (path.isEagerFromRoot()) {
                eager.add(path);
            }
        }
        if (eager.isEmpty()) {
            return;
        }
        // The query itself, and the count query of a page.
        int own = 1 + (result instanceof Page<?> && takesAPage(method) ? 1 : 0);
        int left = Math.max(0, statements - own);
        String rootName = model.entityName(rootClass).orElse(rootClass.getSimpleName());
        CallContext context = resolver.resolve(repository, method, roots.size());
        boolean paged = takesAPage(method);
        for (AssociationPath path : eager) {
            List<Object> owners = path.owners(roots);
            int queries = Math.min(left, (path.lazyLoads(owners) + batchSize - 1) / batchSize);
            left -= queries;
            Finding found = report.add(key(context, rootName, path, paged), queries > 0, queries, announceAt);
            if (found != null) {
                log.info("N+1 queries: {}", found);
            }
        }
    }

    private static FetchwiseReport.Key key(CallContext context, String rootName, AssociationPath path, boolean paged) {
        String site = context.callSite();
        int at = site.indexOf('@');
        int collections = 0;
        for (AssociationPath p = path; p != null; p = p.parent()) {
            collections += p.isCollection() ? 1 : 0;
        }
        return new FetchwiseReport.Key(site.substring(0, at), site.substring(at + 1), context.endpoint(),
                rootName, path.path(), collections, paged, true);
    }

    private static boolean takesAPage(Method method) {
        for (Class<?> type : method.getParameterTypes()) {
            if (Pageable.class.isAssignableFrom(type)) {
                return true;
            }
        }
        return false;
    }
}
