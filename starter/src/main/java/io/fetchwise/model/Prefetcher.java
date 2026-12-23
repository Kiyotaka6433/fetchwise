package io.fetchwise.model;

import jakarta.persistence.EntityManager;
import jakarta.persistence.FlushModeType;
import jakarta.persistence.PersistenceUnitUtil;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Loads an association for many owners at once with one id-IN join fetch per path. The owners are
 * already in the persistence context, so Hibernate fills their collections and proxies in place.
 */
public final class Prefetcher {

    static final int CHUNK = 500;

    private final PersistenceUnitUtil util;

    public Prefetcher(PersistenceUnitUtil util) {
        this.util = util;
    }

    /** Prefetches {@code path} for the owners reachable from {@code roots}. Returns the statements run. */
    public int prefetch(EntityManager em, AssociationPath path, List<?> roots) {
        return prefetchOwners(em, path, path.owners(roots));
    }

    /** Prefetches {@code path} for exactly these owners. Returns the statements run. */
    public int prefetchOwners(EntityManager em, AssociationPath path, List<?> owners) {
        Set<Object> ids = new LinkedHashSet<>();
        for (Object owner : owners) {
            if (!path.isLoadedOn(owner)) {
                Object id = util.getIdentifier(owner);
                if (id != null) {
                    ids.add(id);
                }
            }
        }
        if (ids.isEmpty()) {
            return 0;
        }
        return run(em, "select distinct o from " + path.ownerEntityName() + " o left join fetch o."
                + path.relativePath() + " where o." + path.ownerIdAttribute() + " in :ids", ids);
    }

    /**
     * Statements a chain prefetch runs per chunk: one join when the path is a to-one, two when it is a
     * collection, because joining two collections multiplies rows and Hibernate refuses two bags.
     */
    public static int chainStatements(AssociationPath path) {
        return path.isCollection() ? 2 : 1;
    }

    /**
     * Prefetches a depth-2 {@code path} together with its lazy depth-1 parent, e.g.
     * {@code comments.author}, so neither the parent nor the path lazy-loads.
     */
    public int prefetchChain(EntityManager em, AssociationPath path, List<?> roots) {
        AssociationPath parent = path.parent();
        if (parent == null || parent.parent() != null) {
            throw new IllegalArgumentException("chain prefetch needs a depth-2 path: " + path);
        }
        Set<Object> ids = new LinkedHashSet<>();
        for (Object root : roots) {
            if (!parent.isLoadedOn(root)) {
                Object id = util.getIdentifier(root);
                if (id != null) {
                    ids.add(id);
                }
            }
        }
        if (ids.isEmpty()) {
            return 0;
        }
        if (path.isCollection()) {
            return prefetch(em, parent, roots) + prefetch(em, path, roots);
        }
        return run(em, "select distinct o from " + parent.ownerEntityName() + " o left join fetch o."
                + parent.relativePath() + " p left join fetch p." + path.relativePath()
                + " where o." + parent.ownerIdAttribute() + " in :ids", ids);
    }

    private static int run(EntityManager em, String hql, Set<Object> ids) {
        List<Object> all = new ArrayList<>(ids);
        int statements = 0;
        for (int from = 0; from < all.size(); from += CHUNK) {
            List<Object> chunk = all.subList(from, Math.min(all.size(), from + CHUNK));
            em.createQuery(hql)
                    .setParameter("ids", chunk)
                    // Never flush pending changes early because of a prefetch.
                    .setFlushMode(FlushModeType.COMMIT)
                    .getResultList();
            statements++;
        }
        return statements;
    }
}
