package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.fetchwise.FetchwiseReport;
import io.fetchwise.FetchwiseReport.Finding;
import io.fetchwise.FetchwiseReport.Kind;
import io.fetchwise.it.Fixture.Library;
import io.fetchwise.it.Fixture.Publisher;
import io.fetchwise.it.Fixture.PublisherRepository;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Open-in-view is off and nothing is transactional, so every repository call of a request has a session
 * of its own. A loop is still a loop.
 */
@SpringBootTest(classes = Fixture.App.class, properties = {
        "fetchwise.mode=OBSERVE",
        "spring.datasource.url=jdbc:h2:mem:sessionless;DB_CLOSE_DELAY=-1",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.jpa.open-in-view=false"})
class RequestsWithoutASessionTest {

    private static boolean seeded;

    @Autowired Library library;
    @Autowired PublisherRepository publishers;
    @Autowired EntityManagerFactory emf;
    @Autowired FetchwiseReport report;
    @Autowired PlatformTransactionManager transactions;

    private List<Long> ids;
    private MockMvc mvc;

    @RestController
    class Pages {
        @GetMapping("/each/{count}")
        int each(@PathVariable("count") int count) {
            return ids.stream().limit(count).mapToInt(id -> publishers.findById(id).orElseThrow().getName().length()).sum();
        }

        /** Each round is a transaction of its own, as when a controller calls a service in a loop. */
        @GetMapping("/transactions/{count}")
        int transactions(@PathVariable("count") int count) {
            int sum = 0;
            for (Long id : ids.subList(0, count)) {
                sum += new TransactionTemplate(transactions)
                        .execute(tx -> publishers.findById(id).orElseThrow().getName().length());
            }
            return sum;
        }

        /** Hands out proxies without asking the database. */
        @GetMapping("/references")
        void references() {
            for (Long id : ids) {
                Publisher reference = publishers.getReferenceById(id);
                assertThat(reference).isNotNull();
            }
        }

        @GetMapping("/fails")
        void fails() {
            each(4);
            throw new IllegalStateException("after the queries");
        }
    }

    @BeforeEach
    void start() {
        if (!seeded) {
            library.seed(6, 0, 0);
            seeded = true;
        }
        ids = publishers.findAll().stream().map(p -> (Long) emf.getPersistenceUnitUtil().getIdentifier(p)).toList();
        mvc = MockMvcBuilders.standaloneSetup(new Pages()).build();
        report.reset();
    }

    @Test
    void aLoopIsFoundAndCountedPerRequest() throws Exception {
        assertThat(new QueryCounter(emf).count(() -> perform("/each/5"))).isEqualTo(5);
        perform("/each/1");
        assertThat(report.findings()).singleElement().satisfies(f -> {
            assertThat(f.kind()).isEqualTo(Kind.QUERY_PER_VALUE);
            assertThat(f.repositoryMethod()).isEqualTo("PublisherRepository.findById");
            assertThat(f.calledFrom()).matches("RequestsWithoutASessionTest\\$Pages\\.each:\\d+");
            assertThat(f.endpoint()).isEqualTo("GET /each/{count}");
            assertThat(f.calls()).isEqualTo(2);
            assertThat(f.affectedCalls()).isEqualTo(1);
            assertThat(f.extraQueries()).isEqualTo(5);
        });
    }

    @Test
    void severalTransactionsInOneRequestAreOneLoop() {
        perform("/transactions/4");
        assertThat(report.findings()).singleElement().extracting(Finding::extraQueries).isEqualTo(4L);
    }

    @Test
    void oneCallInEachOfSeveralRequestsIsNoLoop() {
        LongStream.range(0, 5).forEach(i -> perform("/each/1"));
        LongStream.range(0, 5).forEach(i -> perform("/transactions/1"));
        assertThat(report.findings()).isEmpty();
    }

    @Test
    void callsThatRanNoQueryAreNotCounted() {
        assertThat(new QueryCounter(emf).count(() -> perform("/references"))).isZero();
        assertThat(report.findings()).isEmpty();
    }

    @Test
    void aRequestThatFailsIsReportedToo() {
        assertThatThrownBy(() -> perform("/fails")).hasRootCauseMessage("after the queries");
        assertThat(report.findings()).singleElement().extracting(Finding::extraQueries).isEqualTo(4L);
    }

    @Test
    void outsideARequestThereIsNothingToCountIn() {
        new Pages().each(5);
        assertThat(report.findings()).isEmpty();
    }

    private int perform(String path) {
        try {
            return mvc.perform(get(path)).andReturn().getResponse().getStatus();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
