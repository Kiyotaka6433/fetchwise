package io.fetchwise;

import io.fetchwise.FetchwiseProperties.Mode;
import io.fetchwise.FetchwiseReport.Finding;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestContextAnnotationUtils;
import org.springframework.test.context.support.AbstractTestExecutionListener;

/** Does the work of {@link FailOnNPlusOne}. Registered in {@code META-INF/spring.factories}. */
final class FailOnNPlusOneListener extends AbstractTestExecutionListener {

    /** A real server closes its session after the client has the response, so the last one may still be open. */
    private static final long WAIT_NANOS = TimeUnit.MILLISECONDS.toNanos(500);

    /**
     * After-callbacks run from the highest order to the lowest. This one comes after the test's
     * transaction has ended (4000), so the report is complete, and before {@code @DirtiesContext} (3000)
     * closes the application.
     */
    @Override
    public int getOrder() {
        return 3500;
    }

    @Override
    public void beforeTestMethod(TestContext test) {
        if (annotation(test) != null) {
            report(test).reset();
        }
    }

    @Override
    public void afterTestMethod(TestContext test) throws InterruptedException {
        FailOnNPlusOne annotation = annotation(test);
        if (annotation == null || test.getTestException() != null) {
            return;
        }
        RepositoryCallInterceptor calls = test.getApplicationContext().getBean(RepositoryCallInterceptor.class);
        long start = System.nanoTime();
        while (calls.openSessions() > 0 && System.nanoTime() - start < WAIT_NANOS) {
            Thread.sleep(5);
        }
        Set<String> allowed = Set.of(annotation.allow());
        List<Finding> found = report(test).findings().stream()
                .filter(f -> !isIn(test.getTestClass(), f.calledFrom()))
                .filter(f -> !allowed.contains(f.repositoryMethod())
                        && !allowed.contains(String.valueOf(f.association()))
                        && !allowed.contains(f.calledFrom().replaceFirst(":\\d+$", "")))
                .toList();
        if (!found.isEmpty()) {
            throw new AssertionError("The application ran N+1 queries in this test. Fix them, or accept one by name"
                    + " with @FailOnNPlusOne(allow = ...)." + System.lineSeparator() + FetchwiseReport.numbered(found));
        }
    }

    private static FailOnNPlusOne annotation(TestContext test) {
        return TestContextAnnotationUtils.findMergedAnnotation(test.getTestClass(), FailOnNPlusOne.class);
    }

    /** The report, or an error if this application can't fill it: passing without looking would mislead. */
    private static FetchwiseReport report(TestContext test) {
        ApplicationContext context = test.getApplicationContext();
        ObjectProvider<FetchwiseProperties> properties = context.getBeanProvider(FetchwiseProperties.class);
        FetchwiseProperties p = properties.getIfAvailable();
        if (p == null || context.getBeanProvider(RepositoryCallInterceptor.class).getIfAvailable() == null) {
            throw new IllegalStateException("@FailOnNPlusOne found no active fetchwise in this application. It needs Spring"
                    + " Data JPA with one (or a primary) EntityManagerFactory, and fetchwise.enabled must not be false."
                    + " A test of one slice, such as @DataJpaTest, also needs"
                    + " @ImportAutoConfiguration(FetchwiseAutoConfiguration.class).");
        }
        if (p.getMode() != Mode.OBSERVE) {
            throw new IllegalStateException("@FailOnNPlusOne needs fetchwise.mode=OBSERVE, but this test sets it to "
                    + p.getMode() + ".");
        }
        return context.getBean(FetchwiseReport.class);
    }

    /** Whether {@code "OwnerTest.names:12"} is a method of the test class, one it extends or one around it. */
    private static boolean isIn(Class<?> testClass, String calledFrom) {
        if (testClass == null || testClass == Object.class) {
            return false;
        }
        String name = testClass.getName().substring(testClass.getName().lastIndexOf('.') + 1);
        // "OwnerTest$1.run" is an anonymous class in a test; "OwnerTest$Service.run" can be the code under test.
        return calledFrom.matches(Pattern.quote(name) + "(\\$\\d+)?\\..*")
                || isIn(testClass.getSuperclass(), calledFrom) || isIn(testClass.getEnclosingClass(), calledFrom);
    }
}
