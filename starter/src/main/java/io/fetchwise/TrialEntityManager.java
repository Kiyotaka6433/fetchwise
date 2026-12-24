package io.fetchwise;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Query;
import jakarta.persistence.criteria.CriteriaQuery;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.util.ClassUtils;

/**
 * The entity manager that the repositories use while fixes can be tried. It passes everything on, and during
 * a {@link Trial} adds the entity graph of the running repository call to its query.
 */
final class TrialEntityManager implements InvocationHandler {

    private final EntityManager target;

    private TrialEntityManager(EntityManager target) {
        this.target = target;
    }

    static EntityManager wrap(EntityManager target) {
        return (EntityManager) Proxy.newProxyInstance(target.getClass().getClassLoader(),
                ClassUtils.getAllInterfaces(target), new TrialEntityManager(target));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (method.getName().equals("equals") && args != null && args.length == 1) {
            return proxy == args[0];
        }
        Trial.Graph graph = Trial.graph();
        try {
            if (graph == null) {
                return method.invoke(target, args);
            }
            if (method.getName().equals("find") && args[0] == graph.type(target)) {
                return find(graph, args);
            }
            Object result = method.invoke(target, args);
            if (result instanceof Query query && selectsEntities(method.getName(), args)) {
                query.setHint(Trial.Graph.hint(), graph.build(target));
            }
            return result;
        } catch (InvocationTargetException e) {
            throw e.getTargetException();
        }
    }

    private Object find(Trial.Graph graph, Object[] args) {
        Map<String, Object> hints = new HashMap<>();
        LockModeType lock = null;
        for (int i = 2; i < args.length; i++) {
            if (args[i] instanceof Map<?, ?> given) {
                given.forEach((name, value) -> hints.put((String) name, value));
            } else if (args[i] instanceof LockModeType mode) {
                lock = mode;
            }
        }
        hints.put(Trial.Graph.hint(), graph.build(target));
        return lock == null ? target.find((Class<?>) args[0], args[1], hints)
                : target.find((Class<?>) args[0], args[1], lock, hints);
    }

    /** Spring Data sets a graph on the query for the entities, and not on the one that counts them for a page. */
    private static boolean selectsEntities(String method, Object[] args) {
        if (!method.equals("createQuery") && !method.equals("createNamedQuery")) {
            return false;
        }
        Class<?> result = args.length > 1 && args[1] instanceof Class<?> type ? type
                : args[0] instanceof CriteriaQuery<?> criteria ? criteria.getResultType() : null;
        if (result != null && (Number.class.isAssignableFrom(result) || result == Boolean.class)) {
            return false;
        }
        return !(args[0] instanceof String query)
                || !query.stripLeading().toLowerCase(Locale.ROOT).matches("(?s)(select\\s+count\\s*\\(|update\\s|delete\\s).*");
    }
}
