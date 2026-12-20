package io.fetchwise.context;

import java.lang.StackWalker.StackFrame;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.util.ClassUtils;

/**
 * Builds a {@link CallContext} from the stack and, when present, the current HTTP request.
 *
 * <p>An application frame is one in the application's own packages: Spring Boot's
 * auto-configuration packages (the {@code @SpringBootApplication} package and below) unless
 * {@code fetchwise.application-packages} says otherwise. Telling frameworks apart by name prefix
 * alone fails for apps that live under a framework's namespace; Spring PetClinic is
 * {@code org.springframework.samples.petclinic}. The prefix list is only the fallback when no
 * packages are known.
 */
public final class ContextResolver {

    /** Fallback when the application's packages are unknown: everything not under these is application code. */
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

    /**
     * Where a walk can stop: below these frames sit only the servlet container and its filters, so a
     * repository call has no application caller further down.
     */
    private static final String[] BOUNDARIES = {
            "org.springframework.web.servlet.DispatcherServlet", "org.springframework.web.servlet.FrameworkServlet",
            "jakarta.servlet.http.HttpServlet"
    };

    /** A walk never goes deeper than this, whatever the stack looks like. */
    static final int MAX_FRAMES = 256;

    private final StackWalker walker = StackWalker.getInstance();
    private final String[] applicationPrefixes;

    /** Uses the framework-prefix fallback to find application frames. */
    public ContextResolver() {
        this(List.of());
    }

    /** @param applicationPackages the application's base packages; empty to use the fallback */
    public ContextResolver(List<String> applicationPackages) {
        this.applicationPrefixes = applicationPackages.stream()
                .filter(p -> !p.isBlank())
                .map(p -> p.endsWith(".") ? p : p + ".")
                .toArray(String[]::new);
    }

    /**
     * @param repository the application's repository interface. The method's own declaring class won't do:
     *                   for an inherited {@code findAll} that is Spring Data's, the same for every repository
     * @param roots      number of entities the call returned
     */
    public CallContext resolve(Class<?> repository, Method repositoryMethod, int roots) {
        List<String> frames = applicationFrames(3);
        String caller = frames.isEmpty() ? "?" : frames.get(0);
        String callSite = repository.getSimpleName() + "." + repositoryMethod.getName()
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

    /**
     * Who is calling a repository method right now.
     *
     * @param frames   up to three application frames with line numbers, innermost first
     * @param endpoint as in {@link CallContext}
     * @param request  an object that stands for the current HTTP request, or null outside one
     */
    public record Caller(List<String> frames, String endpoint, Object request) {
    }

    public Caller caller() {
        List<String> frames = walker.walk(stream -> applicationFrames(stream, 3)
                .map(f -> name(f) + (f.getLineNumber() > 0 ? ":" + f.getLineNumber() : ""))
                .collect(Collectors.toList()));
        return WEB ? new Caller(frames, WebFeatures.addTo(new ArrayList<>()), WebFeatures.currentRequest())
                : new Caller(frames, "none", null);
    }

    /**
     * The value kept under this name for the current HTTP request, created on first use.
     *
     * @param atEnd runs when the request is over
     * @return null outside a request, before a handler is matched, and once the request is over
     */
    public <T> T perRequest(String name, Supplier<T> create, Consumer<T> atEnd) {
        return WEB ? WebFeatures.perRequest(name, create, atEnd) : null;
    }

    /** Up to {@code limit} application frames, innermost first, stopping at the servlet boundary. */
    List<String> applicationFrames(int limit) {
        return walker.walk(stream -> applicationFrames(stream, limit)
                .map(ContextResolver::name)
                .collect(Collectors.toList()));
    }

    private Stream<StackFrame> applicationFrames(Stream<StackFrame> stack, int limit) {
        return stack.limit(MAX_FRAMES)
                .takeWhile(f -> !isBoundary(f.getClassName()))
                .filter(f -> isApplication(f.getClassName()))
                .limit(limit);
    }

    private static String name(StackFrame frame) {
        return simpleName(frame.getClassName()) + "." + frame.getMethodName();
    }

    private static boolean isBoundary(String className) {
        for (String boundary : BOUNDARIES) {
            if (className.equals(boundary)) {
                return true;
            }
        }
        return false;
    }

    boolean isApplication(String className) {
        if (className.contains("$$") || className.contains("$Proxy")) {
            return false;
        }
        int dot = className.lastIndexOf('.');
        if (dot > 0 && OWN_PACKAGES.contains(className.substring(0, dot))) {
            return false;
        }
        if (applicationPrefixes.length > 0) {
            for (String prefix : applicationPrefixes) {
                if (className.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }
        for (String prefix : FRAMEWORK_PREFIXES) {
            if (className.startsWith(prefix)) {
                return false;
            }
        }
        return true;
    }

    private static String simpleName(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }

    /** log2 bucket of a count: 0, 1, 2-3, 4-7, ... */
    static int bucket(int n) {
        return n <= 0 ? 0 : 32 - Integer.numberOfLeadingZeros(n);
    }
}
