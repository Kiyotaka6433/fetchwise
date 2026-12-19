package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.context.CallContext;
import io.fetchwise.context.ContextResolver;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** Which frames end up in a call context. */
class CallSiteTest {

    private final ContextResolver resolver = new ContextResolver(List.of("io.fetchwise.it"));

    private CallContext firstCaller() {
        return resolve();
    }

    private CallContext secondCaller() {
        return resolve();
    }

    private CallContext resolve() {
        try {
            return resolver.resolve(Fixture.AuthorRepository.class, Fixture.AuthorRepository.class.getMethod("findAll"), 3);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void theCallSiteIsTheNearestApplicationFrameAndItsCallersAreFeatures() {
        assertThat(firstCaller().callSite()).isEqualTo("AuthorRepository.findAll@CallSiteTest.resolve");
        assertThat(firstCaller().features()).contains("f1=CallSiteTest.firstCaller", "n=2");
        assertThat(secondCaller().features()).contains("f1=CallSiteTest.secondCaller");
    }

    @Test
    void theWalkStopsAtTheServlet() throws Exception {
        CallContext[] seen = new CallContext[1];
        HttpServlet servlet = new HttpServlet() {
            @Override
            protected void doGet(HttpServletRequest request, HttpServletResponse response) {
                seen[0] = resolve();
            }
        };
        servlet.service(new MockHttpServletRequest("GET", "/"), new MockHttpServletResponse());
        // This test method sits below HttpServlet.service on the stack, so it must not be recorded.
        assertThat(seen[0].features()).anyMatch(f -> f.startsWith("f1=") && f.endsWith(".doGet"))
                .noneMatch(f -> f.startsWith("f2="));
    }
}
