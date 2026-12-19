package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.FetchwiseReport;
import io.fetchwise.FetchwiseReport.Finding;
import io.fetchwise.it.Fixture.Library;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

/** OBSERVE mode: the report names each N+1 and the app's own queries stay exactly as they were. */
@SpringBootTest(classes = Fixture.App.class, properties = {
        "fetchwise.mode=OBSERVE",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.open-in-view=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ReportTest {

    @Autowired Library library;
    @Autowired EntityManagerFactory emf;
    @Autowired FetchwiseReport report;
    QueryCounter queries;

    @BeforeEach
    void seed() {
        library.seed(10, 3, 2);
        queries = new QueryCounter(emf);
    }

    @Test
    void namesTheQueryTheCallerAndTheFixWithoutChangingAnyQuery() {
        for (int i = 0; i < 4; i++) {
            assertThat(queries.count(library::bookCounts)).isEqualTo(1 + 10);
        }
        assertThat(report.findings()).singleElement().satisfies(f -> {
            assertThat(f.repositoryMethod()).isEqualTo("AuthorRepository.findAll");
            assertThat(f.calledFrom()).isEqualTo("Fixture$Library.load");
            assertThat(f.association()).isEqualTo("Author.books");
            assertThat(f.calls()).isEqualTo(4);
            assertThat(f.callsThatReadIt()).isEqualTo(4);
            assertThat(f.extraQueries()).isEqualTo(40);
            assertThat(f.avoidableQueries()).isEqualTo(36);
            assertThat(f.suggestion()).contains("@EntityGraph(attributePaths = \"books\")");
        });
        assertThat(report.toString()).contains("AuthorRepository.findAll", "Author.books", "@EntityGraph");
    }

    @Test
    void takingTheSuggestionRemovesTheFinding() {
        assertThat(queries.count(library::bookCountsWithTheSuggestedFix)).isEqualTo(1);
        assertThat(library.bookCountsWithTheSuggestedFix()).isEqualTo(library.bookCounts());
        assertThat(report.findings()).extracting(Finding::repositoryMethod).containsExactly("AuthorRepository.findAll");
    }

    @Test
    void callsThatReadNothingExtraAreNotFindings() {
        for (int i = 0; i < 5; i++) {
            library.names();
            library.firstAuthorBookCount();
        }
        assertThat(report.findings()).isEmpty();
        assertThat(report.toString()).contains("no N+1");
    }

    @Test
    void theWorstFindingComesFirst() {
        library.reviewCounts();
        assertThat(report.findings()).extracting(Finding::association, Finding::extraQueries)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Author.books.reviews", 30L),
                        org.assertj.core.groups.Tuple.tuple("Author.books", 10L));
    }

    @Test
    void anEntityGraphIsSuggestedForAPageOnlyIfHibernateLimitsItInSql() {
        long authorsLoaded = queries.entitiesLoaded(Fixture.Author.class, () -> emf.unwrap(SessionFactory.class).inSession(session -> session
                .createQuery("select a from Author a left join fetch a.books order by a.id", Object.class)
                .setMaxResults(5).getResultList()));
        assertThat(authorsLoaded).isIn(5L, 10L);        // the page, or every author
        library.pagedBookCounts(0, 5);
        assertThat(report.findings()).singleElement().extracting(Finding::suggestion).asString()
                .contains(authorsLoaded == 5 ? "@EntityGraph" : "default_batch_fetch_size")
                .doesNotContain(authorsLoaded == 5 ? "default_batch_fetch_size" : "@EntityGraph");
    }

    @Test
    void anEntityGraphIsNotSuggestedWhereItWouldJoinTwoLists() {
        library.reviewCounts();
        assertThat(report.findings()).filteredOn(f -> f.association().equals("Author.books.reviews"))
                .singleElement().extracting(Finding::suggestion).asString()
                .contains("default_batch_fetch_size").doesNotContain("@EntityGraph");
    }

    @Test
    void oneLazyLoadIsCountedOnceEvenWhenTwoCallsReturnTheSameEntities() {
        library.loadTwiceThenReadBooks();
        assertThat(report.findings()).extracting(Finding::extraQueries).containsExactly(10L);
    }

    @Test
    void resettingStartsTheReportAgain() {
        library.bookCounts();
        report.reset();
        assertThat(report.findings()).isEmpty();
    }
}
