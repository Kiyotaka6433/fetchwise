package io.fetchwise;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.test.context.TestPropertySource;

/**
 * Put this on a Spring test class to make each test fail if the application runs N+1 queries in it.
 *
 * <pre>{@code
 * @SpringBootTest
 * @AutoConfigureMockMvc
 * @FailOnNPlusOne
 * class OwnerPagesTest { ... }
 * }</pre>
 *
 * <p>It switches fetchwise to {@link FetchwiseProperties.Mode#OBSERVE} for the class. Repository calls
 * made by the test class itself are left out; calls made by the application count.
 *
 * <p>A test can only show an N+1 that its data allows. Give every list at least three rows. In a
 * {@code @Transactional} test, rows saved by the test are already in the persistence context and are
 * not loaded again, so clear it first. Reach the application over HTTP or through a {@code @Transactional}
 * method: repository calls with neither a request nor a transaction are not checked. Don't run such tests in parallel in one JVM: they share a report.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@TestPropertySource(properties = "fetchwise.mode=OBSERVE")
public @interface FailOnNPlusOne {

    /**
     * Findings to accept, each named by its association ({@code "Owner.pets"}), its repository method
     * ({@code "OwnerRepository.findById"}) or the method calling it ({@code "PetTypeFormatter.parse"}).
     */
    String[] allow() default {};
}
