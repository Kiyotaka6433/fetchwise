package io.fetchwise.it;

import org.springframework.test.context.TestContextManager;
import org.springframework.util.ReflectionUtils;

/**
 * Runs sample test classes through Spring's own test callbacks, as JUnit would. The samples have no
 * {@code @Test} methods, so JUnit itself leaves them alone.
 */
public final class SampleRunner {

    private SampleRunner() {
    }

    /** One test method, with the callbacks in the order JUnit's Spring extension makes them. */
    public static void run(Class<?> type, String name) {
        try {
            TestContextManager manager = new TestContextManager(type);
            var constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            Object test = constructor.newInstance();
            var method = ReflectionUtils.findMethod(type, name);
            method.setAccessible(true);
            manager.beforeTestClass();
            manager.prepareTestInstance(test);
            manager.beforeTestMethod(test, method);
            manager.beforeTestExecution(test, method);
            Throwable failure = null;
            try {
                method.invoke(test);
            } catch (java.lang.reflect.InvocationTargetException e) {
                failure = e.getCause();
            }
            manager.afterTestExecution(test, method, failure);
            manager.afterTestMethod(test, method, failure);
            manager.afterTestClass();
            if (failure != null) {
                throw failure;
            }
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new AssertionError("the sample could not run", e);
        }
    }
}
