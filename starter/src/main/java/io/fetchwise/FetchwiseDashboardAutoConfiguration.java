package io.fetchwise;

import java.util.Map;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;

/**
 * The page at {@code /fetchwise/} that shows the report while the application runs. Off unless
 * {@code fetchwise.dashboard.enabled=true}, because it names classes and endpoints to anyone who can open it.
 */
@AutoConfiguration(after = FetchwiseAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = "org.springframework.web.servlet.DispatcherServlet")
@ConditionalOnBean(FetchwiseReport.class)
@ConditionalOnProperty(prefix = "fetchwise.dashboard", name = "enabled", havingValue = "true")
public class FetchwiseDashboardAutoConfiguration {

    @Bean
    HandlerMapping fetchwiseDashboard(FetchwiseReport report, FetchwiseProperties properties, BeanFactory beans) {
        String application = AutoConfigurationPackages.has(beans)
                ? String.join(",", AutoConfigurationPackages.get(beans)) : "";
        DashboardHandler handler = new DashboardHandler(report, properties.getMode(), application);
        SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping(
                Map.of("/fetchwise", handler, "/fetchwise/**", handler));
        // Before the application's own mappings, which may catch every path.
        mapping.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return mapping;
    }
}
