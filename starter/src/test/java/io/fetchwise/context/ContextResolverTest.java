package io.fetchwise.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ContextResolverTest {

    private static final String PETCLINIC_CONTROLLER = "org.springframework.samples.petclinic.owner.OwnerController";

    @Test
    void applicationPackagesWinOverFrameworkPrefixes() {
        // Spring PetClinic lives under org.springframework, which the prefix fallback treats as framework.
        ContextResolver resolver = new ContextResolver(List.of("org.springframework.samples.petclinic"));
        assertThat(resolver.isApplication(PETCLINIC_CONTROLLER)).isTrue();
        assertThat(resolver.isApplication("org.springframework.web.servlet.DispatcherServlet")).isFalse();
        assertThat(resolver.isApplication("org.springframework.samples.petclinicextra.Other")).isFalse();
    }

    @Test
    void proxiesAndFetchwiseItselfAreNeverApplicationFrames() {
        ContextResolver resolver = new ContextResolver(List.of("io.fetchwise", "com.example"));
        assertThat(resolver.isApplication("com.example.OwnerService$$SpringCGLIB$$0")).isFalse();
        assertThat(resolver.isApplication("jdk.proxy2.$Proxy120")).isFalse();
        assertThat(resolver.isApplication("io.fetchwise.RepositoryCallInterceptor")).isFalse();
        assertThat(resolver.isApplication("io.fetchwise.it.Fixture")).isTrue();
    }

    @Test
    void withoutPackagesTheFallbackExcludesFrameworkNamespaces() {
        ContextResolver resolver = new ContextResolver();
        assertThat(resolver.isApplication("com.example.OwnerController")).isTrue();
        assertThat(resolver.isApplication(PETCLINIC_CONTROLLER)).isFalse();
    }

    @Test
    void callSiteNamesTheCallingMethod() throws Exception {
        CallContext context = new ContextResolver(List.of("io.fetchwise.context")
        ).resolve(Object.class.getMethod("toString"), 3);
        // io.fetchwise.context is fetchwise's own package, so this test class can't be its own caller.
        assertThat(context.callSite()).startsWith("Object.toString@");
        assertThat(context.features()).contains("n=2");
    }
}
