package io.fetchwise;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class FetchwiseAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(FetchwiseAutoConfiguration.class));

    @Test
    void oneEntityManagerFactoryGetsAnInterceptor() {
        runner.withBean("one", EntityManagerFactory.class, () -> mock(EntityManagerFactory.class))
                .run(context -> assertThat(context).hasSingleBean(RepositoryCallInterceptor.class));
    }

    @Test
    void anAppWithTwoEntityManagerFactoriesStillStarts() {
        runner.withBean("one", EntityManagerFactory.class, () -> mock(EntityManagerFactory.class))
                .withBean("two", EntityManagerFactory.class, () -> mock(EntityManagerFactory.class))
                .run(context -> assertThat(context).hasNotFailed()
                        .doesNotHaveBean(RepositoryCallInterceptor.class));
    }

    @Test
    void observeModeLogsTheReportWhenTheApplicationStops(CapturedOutput output) {
        runner.withPropertyValues("fetchwise.mode=OBSERVE").run(context -> {
        });
        assertThat(output).contains("fetchwise report:");
    }

    /** With spring.main.lazy-initialization, a bean that nobody asks for is never created. */
    @Test
    void observeModeLogsTheReportInAnApplicationThatStartsLazily(CapturedOutput output) {
        runner.withPropertyValues("fetchwise.mode=OBSERVE")
                .withInitializer(context -> context.addBeanFactoryPostProcessor(
                        new LazyInitializationBeanFactoryPostProcessor()))
                .run(context -> {
                });
        assertThat(output).contains("fetchwise report:");
    }

    @Test
    void otherModesStayQuietWhenTheApplicationStops(CapturedOutput output) {
        runner.run(context -> {
        });
        assertThat(output).doesNotContain("fetchwise report:");
    }

    /** The published POM brings no dependencies, so the starter can land in an application without these. */
    @ParameterizedTest
    @ValueSource(strings = {"org.hibernate", "org.springframework.data", "jakarta.persistence"})
    void anAppWithoutHibernateOrSpringDataJpaStillStarts(String missing) {
        runner.withClassLoader(new FilteredClassLoader(missing))
                .withBean("one", EntityManagerFactory.class, () -> mock(EntityManagerFactory.class))
                .run(context -> assertThat(context).hasNotFailed()
                        .doesNotHaveBean(RepositoryCallInterceptor.class));
    }
}
