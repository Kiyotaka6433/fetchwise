package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.FetchwiseReport;
import io.fetchwise.FetchwiseReport.Finding;
import io.fetchwise.FetchwiseReport.Kind;
import io.fetchwise.it.Fixture.Library;
import io.fetchwise.it.Fixture.Loops;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** OBSERVE mode: loops that use the EntityManager without a repository are reported too. */
@SpringBootTest(classes = Fixture.App.class, properties = {
        "fetchwise.mode=OBSERVE",
        "spring.datasource.url=jdbc:h2:mem:direct;DB_CLOSE_DELAY=-1",
        "spring.jpa.open-in-view=false"})
class DirectQueriesTest {

    private static boolean seeded;

    @Autowired Library library;
    @Autowired Loops loops;
    @Autowired FetchwiseReport report;

    @BeforeEach
    void start() {
        if (!seeded) {
            library.seed(6, 2, 0);
            seeded = true;
        }
        report.reset();
    }

    private Finding only() {
        assertThat(report.findings()).hasSize(1);
        return report.findings().get(0);
    }

    @Test
    void aQueryInALoop() {
        loops.nameOfEachPublisher();
        Finding f = only();
        assertThat(f.kind()).isEqualTo(Kind.REPEATED_SQL);
        assertThat(f.repositoryMethod()).startsWith("EntityManager query on ");
        assertThat(f.calledFrom()).matches("Fixture\\$Loops\\.nameOfEachPublisher:\\d+");
        assertThat(f.extraQueries()).isGreaterThanOrEqualTo(3);
        assertThat(f.avoidableQueries()).isEqualTo(f.extraQueries() - 1);
        assertThat(f.suggestion()).contains("where x in :values");
        assertThat(f.toString()).contains("runs the same SQL");
    }

    @Test
    void aFindInALoop() {
        loops.findEachPublisher();
        assertThat(only().calledFrom()).startsWith("Fixture$Loops.findEachPublisher:");
    }

    @Test
    void aQueryWithoutValuesShouldRunOnce() {
        loops.countAgainAndAgain();
        assertThat(only().extraQueries()).isEqualTo(4);
        assertThat(only().suggestion()).contains("run it once").doesNotContain("in :values");
    }

    @Test
    void lazyLoadsOfEntitiesThatNoRepositoryReturned() {
        loops.booksOfQueriedAuthors();
        assertThat(only().repositoryMethod()).startsWith("Lazy loading of ");
        assertThat(only().extraQueries()).isEqualTo(6);
        assertThat(only().suggestion()).contains("join fetch").contains("default_batch_fetch_size");
    }

    @Test
    void readingPageByPageAndSavingAreNoLoopsToFix() {
        loops.queriedPageByPage();
        loops.persistFive();
        assertThat(report.findings()).isEmpty();
    }

    @Test
    void whatARepositoryRunsIsReportedOnce() {
        loops.oneByOne(4);
        loops.booksOfEachAuthor();
        assertThat(report.findings()).isNotEmpty().noneMatch(f -> f.kind() == Kind.REPEATED_SQL);
    }
}
