package io.fetchwise.context;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Request features. Loaded only when Spring Web and the servlet API are on the classpath. */
final class WebFeatures {

    /** Set by Spring MVC once a handler is matched, e.g. {@code /articles/{slug}}. */
    private static final String PATTERN = "org.springframework.web.servlet.HandlerMapping.bestMatchingPattern";
    private static final int SHORT_VALUE = 12;

    private WebFeatures() {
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

        for (Map.Entry<String, String[]> param : request.getParameterMap().entrySet()) {
            String name = param.getKey();
            features.add("p=" + name);
            String[] values = param.getValue();
            if (values.length == 1 && values[0].length() <= SHORT_VALUE) {
                features.add("pv=" + name + "=" + values[0]);
            }
        }
        // The endpoint feature also gets the parameter-name set, since one pattern can serve several handlers.
        String names = String.join(",", new java.util.TreeSet<>(request.getParameterMap().keySet()));
        features.add("ep+p=" + endpoint + "?" + names);
        return endpoint + "?" + names;
    }
}
