package io.fetchwise.context;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Request features. Loaded only when Spring Web and the servlet API are on the classpath. */
final class WebFeatures {

    /** Set by Spring MVC once a handler is matched, e.g. {@code /articles/{slug}}. */
    private static final String PATTERN = "org.springframework.web.servlet.HandlerMapping.bestMatchingPattern";
    private static final int SHORT_VALUE = 12;
    /** Clients choose parameter names, so how many and how long is capped. */
    private static final int MAX_PARAMETERS = 8;
    private static final int MAX_NAME = 32;

    private WebFeatures() {
    }

    /**
     * The value kept under this name for the current request. The request owns it, so it can't outlive it.
     *
     * @param atEnd runs when the request is over
     * @return null outside a request, before a handler is matched, and once the request is over
     */
    static <T> T perRequest(String name, Supplier<T> create, Consumer<T> atEnd) {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
                || attributes.getRequest().getAttribute(PATTERN) == null) {
            return null;
        }
        HttpServletRequest request = attributes.getRequest();
        synchronized (attributes) {
            try {
                @SuppressWarnings("unchecked")
                T value = (T) attributes.getAttribute(name, RequestAttributes.SCOPE_REQUEST);
                if (value == null) {
                    T created = value = create.get();
                    request.setAttribute(name, created);
                    attributes.registerDestructionCallback(name, () -> {
                        // An asynchronous request is dispatched again with the same attributes: start afresh then.
                        request.removeAttribute(name);
                        atEnd.accept(created);
                    }, RequestAttributes.SCOPE_REQUEST);
                }
                return value;
            } catch (IllegalStateException over) {
                return null; // a thread that outlived its request
            }
        }
    }

    /** The same object for the whole of one request. */
    static Object currentRequest() {
        return RequestContextHolder.getRequestAttributes();
    }

    /** Adds request features and returns the endpoint name. */
    static String addTo(List<String> features) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes servlet)) {
            return "none";
        }
        HttpServletRequest request = servlet.getRequest();
        Object pattern = request.getAttribute(PATTERN);
        String endpoint = request.getMethod() + " " + (pattern != null ? pattern : "?");
        features.add("ep=" + endpoint);
        boolean authenticated = request.getUserPrincipal() != null || request.getHeader("Authorization") != null;
        features.add("auth=" + authenticated);
        Map<String, String> parameters = queryParameters(request.getQueryString());
        parameters.forEach((name, value) -> {
            features.add("p=" + name);
            if (!value.isEmpty() && value.length() <= SHORT_VALUE) {
                features.add("pv=" + name + "=" + value);
            }
        });
        // The endpoint also gets the parameter-name set, since one pattern can serve several handlers.
        String full = endpoint + "?" + String.join(",", parameters.keySet());
        features.add("ep+p=" + full);
        return full;
    }

    /**
     * Parameter names and values as written in the query string, sorted by name; a repeated name has
     * no single value, so it maps to "". Read from the query string rather than with
     * {@code getParameterMap()}, which for a form post reads the request body, and the application
     * may still need that.
     */
    private static Map<String, String> queryParameters(String query) {
        Map<String, String> out = new TreeMap<>();
        if (query == null) {
            return out;
        }
        int from = 0;
        while (from <= query.length() && out.size() < MAX_PARAMETERS) {
            int end = query.indexOf('&', from);
            if (end < 0) {
                end = query.length();
            }
            int equals = query.indexOf('=', from);
            int nameEnd = equals >= 0 && equals < end ? equals : end;
            if (nameEnd > from) {
                String name = query.substring(from, Math.min(nameEnd, from + MAX_NAME));
                String value = nameEnd < end ? query.substring(nameEnd + 1, end) : "";
                out.merge(name, value, (first, second) -> "");
            }
            from = end + 1;
        }
        return out;
    }
}
