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
        Set<Object> ids = new LinkedHashSet<>();
        for (Object owner : path.owners(roots)) {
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
        String hql = "select distinct o from " + path.ownerEntityName() + " o left join fetch o."
                + path.relativePath() + " where o." + path.ownerIdAttribute() + " in :ids";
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
