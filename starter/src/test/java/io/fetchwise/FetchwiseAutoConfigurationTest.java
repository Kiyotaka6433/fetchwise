package io.fetchwise;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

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
}
