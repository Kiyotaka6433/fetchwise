package io.fetchwise;

import io.fetchwise.context.ContextResolver;
import io.fetchwise.model.EntityModel;
import io.fetchwise.model.Prefetcher;
import io.fetchwise.predict.CountingPredictor;
import io.fetchwise.predict.DecisionRule;
import io.fetchwise.predict.LogisticPredictor;
import io.fetchwise.predict.Predictor;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import java.util.List;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.data.repository.core.support.RepositoryFactoryBeanSupport;
import org.springframework.orm.jpa.AbstractEntityManagerFactoryBean;
import org.springframework.util.ClassUtils;

/** Wires fetchwise into every Spring Data repository. Turn it off with {@code fetchwise.enabled=false}. */
@AutoConfiguration(afterName = {
        "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration", // Spring Boot 4
        "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration"    // Spring Boot 3
})
@ConditionalOnClass(name = {
        "jakarta.persistence.EntityManagerFactory",
        "org.hibernate.Session",
        "org.springframework.data.jpa.repository.JpaRepository"
})
@ConditionalOnProperty(prefix = "fetchwise", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(FetchwiseProperties.class)
public class FetchwiseAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    FetchwiseMetrics fetchwiseMetrics() {
        return new FetchwiseMetrics();
    }

    @Bean
    @ConditionalOnMissingBean
    FetchwiseReport fetchwiseReport() {
        return new FetchwiseReport();
    }

    @Bean
    @ConditionalOnMissingBean
    Predictor fetchwisePredictor(FetchwiseProperties properties) {
        return switch (properties.getMode()) {
            case COUNTING_ENDPOINT -> new CountingPredictor(true, properties.getPrior());
            case LEARNED -> new LogisticPredictor(properties.getPrior());
            default -> new CountingPredictor(false, properties.getPrior());
        };
    }

    /** Only for a single (or primary) EntityManagerFactory; with several and no primary, fetchwise stays off. */
    @Bean
    @ConditionalOnSingleCandidate(EntityManagerFactory.class)
    RepositoryCallInterceptor fetchwiseInterceptor(EntityManagerFactory emf, FetchwiseProperties properties,
                                                   Predictor predictor, FetchwiseMetrics metrics,
                                                   FetchwiseReport report,
                                                   BeanFactory beanFactory) {
        int batch = properties.getLazyBatchSize();
        if (batch <= 0) {
            Object configured = emf.getProperties().get("hibernate.default_batch_fetch_size");
            batch = configured == null ? 1 : Integer.parseInt(configured.toString().trim());
        }
        List<String> packages = properties.getApplicationPackages();
        if (packages.isEmpty() && AutoConfigurationPackages.has(beanFactory)) {
            packages = AutoConfigurationPackages.get(beanFactory);
        }
        if (properties.isProve() && properties.getMode() == FetchwiseProperties.Mode.OBSERVE) {
            EntityCounter.install(emf);
        }
        return new RepositoryCallInterceptor(emf, properties, new EntityModel(emf, properties.getMaxDepth()),
                new Prefetcher(emf.getPersistenceUnitUtil()), predictor,
                new DecisionRule(properties.getWasteCost(), batch, properties.getConfidence()), new ContextResolver(packages),
                metrics, report);
    }

    /**
     * Adds the interceptor to each repository proxy, outermost, so it sees whether a session was bound
     * before the repository's own transaction starts. The interceptor bean is looked up on first use to
     * keep this post-processor free of early dependencies.
     */
    @Bean
    static BeanPostProcessor fetchwiseRepositoryHook(ObjectProvider<RepositoryCallInterceptor> interceptor) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof RepositoryFactoryBeanSupport<?, ?, ?> factoryBean) {
                    factoryBean.addRepositoryFactoryCustomizer(factory ->
                            factory.addRepositoryProxyPostProcessor((proxyFactory, info) ->
                                    proxyFactory.addAdvice(0, new LazyAdvice(interceptor, info.getRepositoryInterface()))));
                }
                return bean;
            }
        };
    }

    /**
     * In OBSERVE mode, has Hibernate count statements in every session, for repository calls that open
     * their own. An application that already uses this setting keeps it, and those calls are left out.
     */
    @Bean
    static BeanPostProcessor fetchwiseStatementCounterHook(Environment environment) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof AbstractEntityManagerFactoryBean factory
                        && Binder.get(environment).bind("fetchwise.mode", FetchwiseProperties.Mode.class)
                                .orElse(null) == FetchwiseProperties.Mode.OBSERVE) {
                    factory.getJpaPropertyMap().putIfAbsent("hibernate.session.events.auto",
                            StatementCounter.class.getName());
                }
                return bean;
            }
        };
    }

    /**
     * With {@code fetchwise.prove=true}, gives the repositories an entity manager that can try an entity
     * graph, and has Hibernate show each statement to {@link TrialInspector}.
     */
    @Bean
    static BeanPostProcessor fetchwiseTrialHook(Environment environment) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof AbstractEntityManagerFactoryBean factory && proves(environment)) {
                    factory.getJpaPropertyMap().compute(AvailableSettings.STATEMENT_INSPECTOR,
                            (name, own) -> new TrialInspector(inspector(own, factory.getBeanClassLoader())));
                }
                return bean;
            }

            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                return bean instanceof EntityManager em && proves(environment) ? TrialEntityManager.wrap(em) : bean;
            }
        };
    }

    /** Hibernate takes an object, a class or the name of one. */
    private static StatementInspector inspector(Object own, ClassLoader loader) {
        if (own == null || own instanceof StatementInspector) {
            return (StatementInspector) own;
        }
        Class<?> type = own instanceof Class<?> c ? c : ClassUtils.resolveClassName(own.toString(), loader);
        return (StatementInspector) BeanUtils.instantiateClass(type);
    }

    /** Read from the environment, because the settings bean does not exist yet when this is needed. */
    static boolean proves(Environment environment) {
        Binder binder = Binder.get(environment);
        return binder.bind("fetchwise.prove", Boolean.class).orElse(false)
                && binder.bind("fetchwise.mode", FetchwiseProperties.Mode.class).orElse(null)
                        == FetchwiseProperties.Mode.OBSERVE;
    }

    /** In OBSERVE mode, logs the whole report when the application stops. */
    @Bean
    @Lazy(false) // or it would never exist, and never report, with spring.main.lazy-initialization
    DisposableBean fetchwiseReportOnShutdown(FetchwiseProperties properties, FetchwiseReport report) {
        return () -> {
            if (properties.getMode() == FetchwiseProperties.Mode.OBSERVE) {
                LoggerFactory.getLogger(FetchwiseReport.class).info("{}", report);
            }
        };
    }

    private static final class LazyAdvice implements MethodInterceptor {
        private final ObjectProvider<RepositoryCallInterceptor> interceptor;
        private final Class<?> repository;
        private volatile MethodInterceptor delegate;

        LazyAdvice(ObjectProvider<RepositoryCallInterceptor> interceptor, Class<?> repository) {
            this.interceptor = interceptor;
            this.repository = repository;
        }

        @Override
        public Object invoke(MethodInvocation invocation) throws Throwable {
            MethodInterceptor d = delegate;
            if (d == null) {
                RepositoryCallInterceptor available = interceptor.getIfAvailable();
                d = available != null ? available.forRepository(repository) : MethodInvocation::proceed;
                delegate = d;
            }
            return d.invoke(invocation);
        }
    }
}
