package io.fetchwise;

import jakarta.persistence.EntityManagerFactory;
import jakarta.servlet.Filter;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;

/**
 * Tries the fixes on real requests. Only with {@code fetchwise.mode=OBSERVE} and {@code fetchwise.prove=true},
 * because it runs a request several times more. The application's own server has to listen on plain HTTP.
 */
@AutoConfiguration(after = FetchwiseAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = {"jakarta.servlet.Filter", "org.springframework.web.servlet.DispatcherServlet"})
@ConditionalOnBean(RepositoryCallInterceptor.class)
@ConditionalOnProperty(prefix = "fetchwise", name = "prove", havingValue = "true")
public class FetchwiseProofAutoConfiguration {

    /** One replay at a time, and a short queue: a busy application has to stay usable. */
    @Bean(destroyMethod = "shutdownNow")
    ExecutorService fetchwiseReplays() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16),
                work -> {
                    Thread thread = new Thread(work, "fetchwise-replay");
                    thread.setDaemon(true);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    /** Outermost, so that what the application's own filters load is counted with and without a fix. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 10)
    Filter fetchwiseProofFilter(FetchwiseReport report, EntityManagerFactory emf, RepositoryCallInterceptor interceptor,
                                ExecutorService fetchwiseReplays, Environment environment) {
        if (!FetchwiseAutoConfiguration.proves(environment)) {
            return (request, response, chain) -> chain.doFilter(request, response);
        }
        Prover prover = new Prover(report, emf, interceptor.lazyBatchSize(), new HttpTransport(), fetchwiseReplays);
        return new ProofFilter(prover, request -> {
            // Set once a server is really listening, so not under MockMvc.
            Integer port = environment.getProperty("local.server.port", Integer.class);
            return port != null && port == request.getLocalPort()
                    && !Boolean.TRUE.equals(environment.getProperty("server.ssl.enabled", Boolean.class,
                            environment.containsProperty("server.ssl.key-store") || environment.containsProperty("server.ssl.bundle")
                                    || environment.containsProperty("server.ssl.certificate")));
        });
    }
}
