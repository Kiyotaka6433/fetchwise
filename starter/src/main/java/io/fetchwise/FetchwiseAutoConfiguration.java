package io.fetchwise;

import io.fetchwise.context.ContextResolver;
import io.fetchwise.model.EntityModel;
import io.fetchwise.model.Prefetcher;
import io.fetchwise.predict.CountingPredictor;
import io.fetchwise.predict.DecisionRule;
import io.fetchwise.predict.LogisticPredictor;
import io.fetchwise.predict.Predictor;
import jakarta.persistence.EntityManagerFactory;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import java.util.List;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.data.repository.core.support.RepositoryFactoryBeanSupport;

/** Wires fetchwise into every Spring Data repository. Turn it off with {@code fetchwise.enabled=false}. */
@AutoConfiguration(afterName = "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration")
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
        return new RepositoryCallInterceptor(emf, properties, new EntityModel(emf, properties.getMaxDepth()),
                new Prefetcher(emf.getPersistenceUnitUtil()), predictor,
                new DecisionRule(properties.getWasteCost(), batch, properties.getConfidence()), new ContextResolver(packages), metrics);
    }

    /**
     * Adds the interceptor to each repository proxy, outermost, so it sees whether a session was bound
     * before the repository's own transaction starts. The interceptor bean is looked up on first use to
     * keep this post-processor free of early dependencies.
     */
    @Bean
    static BeanPostProcessor fetchwiseRepositoryHook(ObjectProvider<RepositoryCallInterceptor> interceptor) {
        MethodInterceptor lazy = new MethodInterceptor() {
            private volatile MethodInterceptor delegate;

            @Override
            public Object invoke(MethodInvocation invocation) throws Throwable {
                MethodInterceptor d = delegate;
                if (d == null) {
                    RepositoryCallInterceptor available = interceptor.getIfAvailable();
                    d = available != null ? available : MethodInvocation::proceed;
                    delegate = d;
                }
                return d.invoke(invocation);
            }
        };
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof RepositoryFactoryBeanSupport<?, ?, ?> factoryBean) {
                    factoryBean.addRepositoryFactoryCustomizer(factory ->
                            factory.addRepositoryProxyPostProcessor((proxyFactory, info) ->
                                    proxyFactory.addAdvice(0, lazy)));
                }
                return bean;
            }
        };
    }
}
