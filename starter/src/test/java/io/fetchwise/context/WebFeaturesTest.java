package io.fetchwise.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class WebFeaturesTest {

    /** For a form post, asking the container for parameters consumes the request body. */
    private static MockHttpServletRequest request(String method, String query) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/owners") {
            @Override
            public Map<String, String[]> getParameterMap() {
                throw new AssertionError("reading parameters can consume the request body");
            }
        };
        request.setQueryString(query);
        request.setAttribute("org.springframework.web.servlet.HandlerMapping.bestMatchingPattern", "/owners");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return request;
    }

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void parametersComeFromTheQueryStringOnly() {
        request("GET", "page=2&lastName=a+long+value+over+the+limit&flag&page=3");
        List<String> features = new ArrayList<>();
        assertThat(WebFeatures.addTo(features)).isEqualTo("GET /owners?flag,lastName,page");
        assertThat(features).contains("p=page", "p=lastName", "p=flag")
                .noneMatch(f -> f.startsWith("pv=lastName"));
    }

    @Test
    void aRequestWithoutAQueryStringHasNoParameters() {
        request("POST", null);
        assertThat(WebFeatures.addTo(new ArrayList<>())).isEqualTo("POST /owners?");
    }
}
