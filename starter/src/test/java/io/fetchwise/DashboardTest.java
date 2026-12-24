package io.fetchwise;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.fetchwise.FetchwiseReport.Key;
import io.fetchwise.FetchwiseReport.RepeatKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

class DashboardTest {

    @Configuration
    @EnableWebMvc
    static class Mvc {
    }

    private static final AutoConfigurations FETCHWISE = AutoConfigurations.of(
            FetchwiseAutoConfiguration.class, FetchwiseDashboardAutoConfiguration.class);

    private final WebApplicationContextRunner off = new WebApplicationContextRunner()
            .withUserConfiguration(Mvc.class).withConfiguration(FETCHWISE);
    private final WebApplicationContextRunner on = off.withPropertyValues("fetchwise.dashboard.enabled=true");

    private static MockHttpServletResponse get_(WebApplicationContext context, String path) throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        return mvc.perform(get(path)).andReturn().getResponse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/fetchwise", "/fetchwise/", "/fetchwise/report.json", "/fetchwise/app.js"})
    void nothingIsServedUnlessTurnedOn(String path) {
        off.run(context -> assertThat(get_(context, path).getStatus()).isEqualTo(404));
    }

    @Test
    void thePageAndItsFilesAreServed() {
        on.run(context -> {
            MockHttpServletResponse page = get_(context, "/fetchwise/");
            assertThat(page.getStatus()).isEqualTo(200);
            assertThat(page.getContentType()).startsWith("text/html");
            assertThat(page.getHeader("Content-Security-Policy")).contains("default-src 'none'");
            assertThat(page.getContentAsString()).contains("app.js", "app.css");
            assertThat(get_(context, "/fetchwise/app.js").getContentType()).startsWith("text/javascript");
            assertThat(get_(context, "/fetchwise/app.css").getContentType()).startsWith("text/css");
            assertThat(get_(context, "/fetchwise/app.woff2").getContentType()).isEqualTo("font/woff2");
            assertThat(page.getHeader("Content-Security-Policy")).contains("font-src 'self'");
        });
    }

    /** The page's own links are relative, so they need the slash. */
    @Test
    void theAddressWithoutASlashLeadsToThePage() {
        on.run(context -> {
            MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
            MockHttpServletResponse response = mvc.perform(get("/shop/fetchwise").contextPath("/shop"))
                    .andReturn().getResponse();
            assertThat(response.getStatus()).isEqualTo(302);
            assertThat(response.getRedirectedUrl()).isEqualTo("fetchwise/");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"/fetchwise/other.txt", "/fetchwise/../FetchwiseReport.class", "/fetchwise/a/app.js"})
    void onlyItsOwnFilesAreServed(String path) {
        on.run(context -> assertThat(get_(context, path).getStatus()).isBetween(400, 404));
    }

    @Test
    void itCanOnlyBeRead() {
        on.run(context -> {
            MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
            assertThat(mvc.perform(post("/fetchwise/report.json")).andReturn().getResponse().getStatus()).isEqualTo(405);
        });
    }

    @Test
    void theReportIsServedAsJson() {
        on.withPropertyValues("fetchwise.mode=OBSERVE").run(context -> {
            FetchwiseReport report = context.getBean(FetchwiseReport.class);
            report.add(new Key("OwnerRepository.findAll", "OwnerController.list", "GET /owners?page", "Owner", "pets",
                    1, false, false), true, 10, 3);
            MockHttpServletResponse response = get_(context, "/fetchwise/report.json");
            assertThat(response.getContentType()).startsWith("application/json");
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
            assertThat(response.getContentAsString()).contains("\"mode\":\"OBSERVE\"", "\"startedAt\":",
                    "\"kind\":\"LAZY_ASSOCIATION\"", "\"repositoryMethod\":\"OwnerRepository.findAll\"",
                    "\"calledFrom\":\"OwnerController.list\"", "\"endpoint\":\"GET /owners?page\"",
                    "\"association\":\"Owner.pets\"", "\"calls\":1", "\"affectedCalls\":1", "\"extraQueries\":10",
                    "\"avoidableQueries\":9", "\"suggestion\":\"@EntityGraph(attributePaths = \\\"pets\\\")");
        });
    }

    @Test
    void theProofsAreInTheJson() {
        FetchwiseReport report = new FetchwiseReport();
        Proof.Attempt best = new Proof.Attempt(java.util.List.of("a graph"), new Proof.Run(2, 5), null);
        Proof.Attempt failed = new Proof.Attempt(java.util.List.of("a batch"), null, "failed");
        report.addProof(new Proof("GET /owners", new Proof.Run(7, 5), java.util.List.of(best, failed), best,
                java.util.List.of(), java.util.List.of("other callers"), false, null));
        assertThat(ReportJson.write(report, FetchwiseProperties.Mode.OBSERVE, 5, "shop")).contains(
                "\"proofs\":[{\"endpoint\":\"GET /owners\",\"queries\":7,\"attempts\":["
                        + "{\"changes\":[\"a graph\"],\"queries\":2,\"best\":true,\"rejected\":null},"
                        + "{\"changes\":[\"a batch\"],\"queries\":null,\"best\":false,\"rejected\":\"failed\"}],"
                        + "\"notTried\":[],\"careful\":[\"other callers\"],\"responseVaries\":false,\"problem\":null}]");
    }

    /** Two applications on localhost:8080 share the browser's storage. */
    @Test
    void saysWhichApplicationItIs() {
        on.withInitializer(context -> AutoConfigurationPackages.register(
                        (BeanDefinitionRegistry) context.getBeanFactory(), "com.example.shop"))
                .run(context -> assertThat(get_(context, "/fetchwise/report.json").getContentAsString())
                        .contains("\"application\":\"com.example.shop\""));
        on.run(context -> assertThat(get_(context, "/fetchwise/report.json").getContentAsString())
                .contains("\"application\":\"\""));
    }

    /** Clients choose the names of query parameters, and those are part of the endpoint. */
    @Test
    void textIsEscaped() {
        assertThat(ReportJson.quoted("a\"b\\c\n\u0001\u2028<")).isEqualTo("\"a\\\"b\\\\c\\u000a\\u0001\\u2028\\u003c\"");
        assertThat(ReportJson.quoted(null)).isEqualTo("null");
        assertThat(ReportJson.quoted("é")).isEqualTo("\"é\"");
    }

    /** So that the page can tell a problem that is gone from an endpoint that was not used yet. */
    @Test
    void saysHowOftenEachCallerRan() {
        FetchwiseReport report = new FetchwiseReport();
        for (int i = 0; i < 3; i++) {
            report.addRepeats(new RepeatKey("OwnerRepository.findAll", "OwnerController.list:12", "GET /owners?"), 0, false, 3);
        }
        report.addRepeats(new RepeatKey("PetRepository.findAll", "OwnerController.list:14", "GET /owners?"), 0, false, 3);
        assertThat(report.findings()).isEmpty();
        assertThat(ReportJson.write(report, FetchwiseProperties.Mode.OBSERVE, 5, "shop")).contains(
                "\"seen\":[{\"endpoint\":\"GET /owners\",\"calledFrom\":\"OwnerController.list\",\"times\":3}]");
    }

    @Test
    void anApplicationWithoutAWebServerStillStarts() {
        new ApplicationContextRunner().withConfiguration(FETCHWISE)
                .withPropertyValues("fetchwise.dashboard.enabled=true")
                .withClassLoader(new FilteredClassLoader("org.springframework.web", "jakarta.servlet"))
                .run(context -> assertThat(context).hasNotFailed()
                        .doesNotHaveBean(FetchwiseDashboardAutoConfiguration.class));
    }

    @Test
    void turningFetchwiseOffTurnsThePageOff() {
        on.withPropertyValues("fetchwise.enabled=false").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(get_(context, "/fetchwise/").getStatus()).isEqualTo(404);
        });
    }
}
