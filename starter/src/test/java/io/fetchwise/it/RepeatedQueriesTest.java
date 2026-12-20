package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.FetchwiseReport;
import io.fetchwise.FetchwiseReport.Finding;
import io.fetchwise.FetchwiseReport.Kind;
import io.fetchwise.it.Fixture.Library;
import io.fetchwise.it.Fixture.Loops;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** OBSERVE mode: a repository method called in a loop is reported, with the fix for that kind of loop. */
@SpringBootTest(classes = Fixture.App.class, properties = {
        "fetchwise.mode=OBSERVE",
        "spring.datasource.url=jdbc:h2:mem:repeated;DB_CLOSE_DELAY=-1",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.jpa.open-in-view=false"})
class RepeatedQueriesTest {

    private static boolean seeded;

    @Autowired Library library;
    @Autowired Loops loops;
    @Autowired EntityManagerFactory emf;
    @Autowired FetchwiseReport report;
    @Autowired PlatformTransactionManager transactions;

    @BeforeEach
    void start() {
        if (!seeded) {
            library.seed(6, 2, 0);
            seeded = true;
        }
        report.reset();
    }

    @Test
    void theSameQueryAgainAndAgainShouldBeRunOnceOrCached() {
        loops.sameQuery(7);
        loops.sameQuery(1);
        assertThat(report.findings()).singleElement().satisfies(f -> {
            assertThat(f.kind()).isEqualTo(Kind.SAME_QUERY);
            assertThat(f.repositoryMethod()).isEqualTo("PublisherRepository.countByNameStartingWith");
            assertThat(f.calledFrom()).matches("Fixture\\$Loops\\.sameQuery:\\d+");
            assertThat(f.endpoint()).isEqualTo("none");
            assertThat(f.association()).isNull();
            assertThat(f.calls()).isEqualTo(2);
            assertThat(f.affectedCalls()).isEqualTo(1);
            assertThat(f.extraQueries()).isEqualTo(7);
            assertThat(f.avoidableQueries()).isEqualTo(6);
            assertThat(f.suggestion()).contains("@Cacheable").doesNotContain("findAllById");
            assertThat(f.toString()).contains("runs the same query 7.0 times per transaction (1 of 2 transactions)");
        });
    }

    @Test
    void oneQueryPerIdShouldBecomeOneQueryForAll() {
        QueryCounter queries = new QueryCounter(emf);
        assertThat(queries.count(() -> loops.oneByOne(5))).isEqualTo(1 + 5);
        assertThat(report.findings()).singleElement().satisfies(f -> {
            assertThat(f.repositoryMethod()).isEqualTo("PublisherRepository.findById");
            assertThat(f.calledFrom()).matches("Fixture\\$Loops\\.oneByOne:\\d+");
            assertThat(f.extraQueries()).isEqualTo(5);
            assertThat(f.suggestion()).contains("findAllById");
            assertThat(f.kind()).isEqualTo(Kind.QUERY_PER_VALUE);
            assertThat(f.toString()).contains("one query per value: 5.0 per transaction (1 of 1 transactions)");
        });
    }

    @Test
    void entitiesAsArgumentsAreComparedWithoutTheirOwnEquals() {
        loops.booksOfEachAuthor();
        assertThat(report.findings()).singleElement().extracting(Finding::suggestion).asString()
                .contains("in :").doesNotContain("@Cacheable", "findAllById");
    }

    @Test
    void aPageForEachItemIsALoopButReadingPageByPageIsNot() {
        loops.pageByPage();
        assertThat(report.findings()).isEmpty();
        loops.firstBookOfEachAuthor();
        assertThat(report.findings()).singleElement().extracting(Finding::repositoryMethod)
                .isEqualTo("BookRepository.findByAuthor");
    }

    @Test
    void callsThatAreNoLoopAreNotFindings() {
        loops.sameTwoAgainAndAgain(); // 20 calls, 2 queries
        loops.threeSeparateLines();
        loops.helperFromThreePlaces();
        loops.sameQuery(2);
        loops.writes();
        for (int i = 0; i < 5; i++) {
            loops.sameQuery(1);       // once per transaction
        }
        assertThat(report.findings()).isEmpty();
    }

    @Test
    void theSameQueryFromThreePlacesIsStillRunThreeTimes() {
        loops.helperFromThreePlacesWithOneValue();
        assertThat(report.findings()).singleElement().extracting(Finding::kind, Finding::extraQueries)
                .containsExactly(Kind.SAME_QUERY, 3L);
    }

    @Test
    void requestsInOneTransactionAreCountedSeparately() {
        // A @Transactional test that calls an endpoint several times keeps one session for all of them.
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            for (int i = 0; i < 4; i++) {
                RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/")));
                try {
                    loops.sameQuery(i == 3 ? 5 : 1);
                } finally {
                    RequestContextHolder.resetRequestAttributes();
                }
            }
        });
        assertThat(report.findings()).singleElement().satisfies(f -> {
            assertThat(f.calls()).isEqualTo(4);
            assertThat(f.affectedCalls()).isEqualTo(1);
            assertThat(f.extraQueries()).isEqualTo(5);
        });
    }
}
