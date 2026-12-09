package io.fetchwise.context;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.util.ClassUtils;

/** Builds a {@link CallContext} from the stack and, when present, the current HTTP request. */
public final class ContextResolver {

    private static final String[] FRAMEWORK_PREFIXES = {
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "jakarta.",
            "org.springframework.", "org.hibernate.", "org.apache.", "org.junit.",
            "net.bytebuddy.", "org.aopalliance.", "com.zaxxer.", "org.gradle.", "worker.org.gradle."
    };
    /** fetchwise's own packages; tests and apps under io.fetchwise.* still count as application code. */
    private static final java.util.Set<String> OWN_PACKAGES = java.util.Set.of(
            "io.fetchwise", "io.fetchwise.context", "io.fetchwise.model", "io.fetchwise.predict");
    private static final boolean WEB = ClassUtils.isPresent(
            "org.springframework.web.context.request.RequestContextHolder", ContextResolver.class.getClassLoader())
            && ClassUtils.isPresent("jakarta.servlet.http.HttpServletRequest", ContextResolver.class.getClassLoader());

    private final StackWalker walker = StackWalker.getInstance();

    /** @param roots number of entities the call returned */
    public CallContext resolve(Method repositoryMethod, int roots) {
        List<String> frames = applicationFrames(3);
        String caller = frames.isEmpty() ? "?" : frames.getFirst();
        String callSite = repositoryMethod.getDeclaringClass().getSimpleName() + "." + repositoryMethod.getName()
                + "@" + caller;

        List<String> features = new ArrayList<>();
        for (int i = 1; i < frames.size(); i++) {
            features.add("f" + i + "=" + frames.get(i));
        }
        features.add("n=" + bucket(roots));
        String endpoint = "none";
        if (WEB) {
            endpoint = WebFeatures.addTo(features);
        }
        return new CallContext(callSite, endpoint, features);
    }

    /** Up to {@code limit} frames outside frameworks and proxies, innermost first. */
    List<String> applicationFrames(int limit) {
        return walker.walk(stream -> stream
                .filter(f -> isApplication(f.getClassName()))
                .limit(limit)
                .map(f -> simpleName(f.getClassName()) + "." + f.getMethodName())
                .collect(Collectors.toList()));
    }

    private static boolean isApplication(String className) {
        int dot = className.lastIndexOf('.');
        if (dot > 0 && OWN_PACKAGES.contains(className.substring(0, dot))) {
            return false;
        }
        for (String prefix : FRAMEWORK_PREFIXES) {
            if (className.startsWith(prefix)) {
                return false;
            }
        }
        return !className.contains("$$") && !className.contains("$Proxy");
    }

    private static String simpleName(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }

    /** log2 bucket of a count: 0, 1, 2-3, 4-7, ... */
    static int bucket(int n) {
        return n <= 0 ? 0 : 32 - Integer.numberOfLeadingZeros(n);
    }
}
