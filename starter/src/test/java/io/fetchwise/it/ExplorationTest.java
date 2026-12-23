package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.FetchwiseMetrics;
import io.fetchwise.FetchwiseProperties;
import io.fetchwise.it.Fixture.Library;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Checking whether a prefetched path is still used must not bring the whole N+1 back. An exploration
 * call prefetches for every owner but one and watches whether the application loads that one itself.
 */
@SpringBootTest(classes = Fixture.App.class, properties = {
        "fetchwise.mode=COUNTING",
        "fetchwise.exploration=0",
        "fetchwise.seed=42",
        "fetchwise.min-observations=10",
        "spring.datasource.url=jdbc:h2:mem:exploration;DB_CLOSE_DELAY=-1",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.open-in-view=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ExplorationTest {

    @Autowired Library library;
    @Autowired EntityManagerFactory emf;
    @Autowired FetchwiseMetrics metrics;
    @Autowired FetchwiseProperties properties;
    QueryCounter queries;

    @BeforeEach
    void seed() {
        library.seed(10, 3, 2);
        queries = new QueryCounter(emf);
    }

    private void trainThenAlwaysExplore(Runnable call) {
        for (int i = 0; i < 10; i++) {
            call.run();
        }
        properties.setExploration(1);
    }

    @Test
    void checkingAPathCostsOneQueryNotTheWholeNPlusOne() {
        trainThenAlwaysExplore(library::bookCounts);
        long used = metrics.snapshot().labelsUsed();
        for (int i = 0; i < 20; i++) {
            // authors, books for nine of them, and the tenth one's when the application reads them
            assertThat(queries.count(library::bookCounts)).isEqualTo(3);
        }
        assertThat(metrics.snapshot().labelsUsed()).as("every check still says: used").isEqualTo(used + 20);
        assertThat(library.bookCounts()).isEqualTo(30);
    }

    @Test
    void aPathThatIsNoLongerReadStopsBeingPrefetched() {
        trainThenAlwaysExplore(library::bookCounts);
        for (int i = 0; i < 60; i++) {
            library.names(); // the same repository call, but nobody reads the books
        }
        properties.setExploration(0);
        assertThat(queries.count(library::names)).isEqualTo(1);
    }

    @Test
    void toOneAssociationsAreCheckedTheSameWay() {
        trainThenAlwaysExplore(library::publisherNames);
        assertThat(queries.count(library::publisherNames)).isEqualTo(3);
    }

    @Test
    void aDeeperPathIsCheckedOnOneOfItsOwnOwners() {
        trainThenAlwaysExplore(library::reviewCounts);
        // authors + books for nine + reviews for all but one of their books, then by the application:
        // the tenth author's books, that one book's reviews and the tenth author's three books' reviews
        assertThat(queries.count(library::reviewCounts)).isEqualTo(3 + 1 + 1 + 3);
        assertThat(library.reviewCounts()).isEqualTo(60);
    }

    @Test
    void aChainUnderASingleRootIsCheckedBelowTheRoot() {
        long id = library.firstAuthorId();
        trainThenAlwaysExplore(() -> library.oneAuthorEditorNames(id));
        long used = metrics.snapshot().labelsUsed();
        // author, books, editors of all books but one, and that one when the application reads it
        assertThat(queries.count(() -> library.oneAuthorEditorNames(id))).isEqualTo(4);
        assertThat(metrics.snapshot().labelsUsed()).isEqualTo(used + 1);
    }
}
