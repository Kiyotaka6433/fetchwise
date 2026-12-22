package io.fetchwise.model;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.Hibernate;
import org.hibernate.proxy.HibernateProxy;

/**
 * One prefetchable association path from a root entity, e.g. {@code comments.author}.
 *
 * <p>A path is a chain of hops. Each hop starts at an owner entity, may pass through embeddables
 * ({@code contents.tags}) and ends at an association. {@code parent} is the path that loads this
 * path's owners, or null at depth 1.
 */
public final class AssociationPath {

    private final String path;
    private final AssociationPath parent;
    private final int depth;
    private final String ownerEntityName;
    private final String ownerIdAttribute;
    private final String relativePath;
    private final List<Member> members;
    private final boolean collection;
    private final Class<?> targetType;
    private final String mappedBy;
    private final boolean eager;

    AssociationPath(String path, AssociationPath parent, String ownerEntityName, String ownerIdAttribute,
                    String relativePath, List<Member> members, boolean collection, Class<?> targetType,
                    String mappedBy, boolean eager) {
        this.mappedBy = mappedBy;
        this.eager = eager;
        this.path = path;
        this.parent = parent;
        this.depth = parent == null ? 1 : parent.depth + 1;
        this.ownerEntityName = ownerEntityName;
        this.ownerIdAttribute = ownerIdAttribute;
        this.relativePath = relativePath;
        this.members = List.copyOf(members);
        this.collection = collection;
        this.targetType = targetType;
    }

    public String path() { return path; }
    public AssociationPath parent() { return parent; }
    public int depth() { return depth; }
    public String ownerEntityName() { return ownerEntityName; }
    public String ownerIdAttribute() { return ownerIdAttribute; }
    /** Path from the owner entity, as written in a join fetch, e.g. {@code contents.tags}. */
    public String relativePath() { return relativePath; }
    public boolean isCollection() { return collection; }
    public Class<?> targetType() { return targetType; }
    /** The attribute on the target that owns this association ({@code mappedBy}), or null. */
    public String mappedBy() { return mappedBy; }
    /** Whether this hop is mapped EAGER, so Hibernate loads it while the query that loads its owners runs. */
    public boolean isEager() { return eager; }
    /** Whether every hop from the root is EAGER, so a query for the roots loads this path too. */
    public boolean isEagerFromRoot() { return eager && (parent == null || parent.isEagerFromRoot()); }

    /** Marker for "can't tell without loading something", e.g. an uninitialized proxy owner. */
    public static final Object UNREACHABLE = new Object();

    /**
     * Reads the association value from an owner without initializing anything. Returns
     * {@link #UNREACHABLE} when the owner is an uninitialized proxy.
     */
    public Object read(Object owner) {
        Object current = owner;
        if (current instanceof HibernateProxy proxy) {
            if (proxy.getHibernateLazyInitializer().isUninitialized()) {
                return UNREACHABLE;
            }
            current = proxy.getHibernateLazyInitializer().getImplementation();
        }
        for (Member member : members) {
            if (current == null) {
                return null;
            }
            current = readMember(member, current);
        }
        return current;
    }

    /** True if the association on this owner holds data (or is null), false if it is still lazy. */
    public boolean isLoadedOn(Object owner) {
        Object value = read(owner);
        if (value == UNREACHABLE) {
            return false;
        }
        return value == null || Hibernate.isInitialized(value);
    }

    /** True if the association on this owner is non-null and initialized: evidence it was used. */
    public boolean isUsedOn(Object owner) {
        Object value = read(owner);
        return value != null && value != UNREACHABLE && Hibernate.isInitialized(value);
    }

    /** The entities this path reaches from one owner, if it is loaded. Used to find depth+1 owners. */
    public void collectTargets(Object owner, List<Object> out) {
        Object value = read(owner);
        if (value == null || value == UNREACHABLE || !Hibernate.isInitialized(value)) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            out.addAll(map.values());
        } else if (value instanceof Collection<?> c) {
            out.addAll(c);
        } else {
            out.add(value);
        }
    }

    /** The owners of this path reachable from the roots right now, without loading anything. */
    public List<Object> owners(List<?> roots) {
        if (parent == null) {
            return new ArrayList<>(roots);
        }
        List<Object> parentOwners = parent.owners(roots);
        List<Object> out = new ArrayList<>();
        for (Object o : parentOwners) {
            parent.collectTargets(o, out);
        }
        return out;
    }

    /**
     * How many loads Hibernate would run to walk this path for these owners one at a time: one per
     * owner for a collection, but one per distinct target for a to-one, because owners that share a
     * target share its proxy. Null associations need no load.
     */
    public int lazyLoads(List<?> owners) {
        Set<Object> loads = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Object owner : owners) {
            Object value = read(owner);
            if (value != null) {
                loads.add(collection || value == UNREACHABLE ? owner : value);
            }
        }
        return loads.size();
    }

    private static Object readMember(Member member, Object target) {
        try {
            if (member instanceof Field field) {
                return field.get(target);
            }
            return ((Method) member).invoke(target);
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException("fetchwise could not read " + member, e);
        }
    }

    @Override
    public String toString() {
        return path;
    }
}
