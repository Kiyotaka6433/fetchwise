package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.FetchwiseMetrics;
import io.fetchwise.it.Fixture.Library;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

@SpringBootTest(classes = Fixture.App.class, properties = {
        "fetchwise.mode=COUNTING",
        "fetchwise.exploration=0",
        "fetchwise.min-observations=10",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.open-in-view=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class CountingModeTest {

    @Autowired Library library;
    @Autowired EntityManagerFactory emf;
    @Autowired FetchwiseMetrics metrics;
    QueryCounter queries;

    @BeforeEach
    void seed() {
        library.seed(10, 3, 2);
        queries = new QueryCounter(emf);
    }

    @Test
    void lazyUntilEnoughLabelsThenOnePrefetchReplacesTheNPlusOne() {
        for (int i = 0; i < 10; i++) {
            assertThat(queries.count(library::bookCounts)).isEqualTo(1 + 10);
        }
        // The publisher was never touched, so only books is prefetched.
        assertThat(queries.count(library::bookCounts)).isEqualTo(2);
        assertThat(library.bookCounts()).isEqualTo(30);
    }

    @Test
    void depthTwoPathsArePrefetchedAfterTheirParent() {
        for (int i = 0; i < 10; i++) {
            assertThat(queries.count(library::reviewCounts)).isEqualTo(1 + 10 + 30);
        }
        assertThat(queries.count(library::reviewCounts)).isEqualTo(3);
        assertThat(library.reviewCounts()).isEqualTo(60);
    }

    @Test
    void aPathReadForOneOwnerOutOfTenIsNotUsed() {
        // Lazily this costs one extra query; prefetching for all ten owners would not be cheaper.
        for (int i = 0; i < 30; i++) {
            assertThat(queries.count(library::firstAuthorBookCount)).isEqualTo(2);
        }
        assertThat(metrics.snapshot().prefetchedPaths()).isZero();
    }

    @Test
    void toOneAssociationsArePrefetchedToo() {
        for (int i = 0; i < 10; i++) {
            assertThat(queries.count(library::publisherNames)).isEqualTo(1 + 10);
        }
        assertThat(queries.count(library::publisherNames)).isEqualTo(2);
    }

    @Test
    void pagedQueriesGetPrefetchedWithoutInMemoryPagination() {
        for (int i = 0; i < 10; i++) {
            // select + count + one books query per author on the page
            assertThat(queries.count(() -> library.pagedBookCounts(0, 5))).isEqualTo(2 + 5);
        }
        assertThat(queries.count(() -> library.pagedBookCounts(0, 5))).isEqualTo(3);
        assertThat(library.pagedBookCounts(1, 5)).isEqualTo(15);
    }

    @Test
    void callsWithoutABoundSessionAreLeftAlone() {
        long before = metrics.snapshot().skippedNoSession();
        library.detachedNames();
        assertThat(metrics.snapshot().skippedNoSession()).isEqualTo(before + 1);
    }

    @Test
    void prefetchNeverFlushesPendingChangesEarly() {
        Long publisherId = emf.createEntityManager()
                .createQuery("select min(p.id) from Publisher p", Long.class).getSingleResult();
        for (int i = 0; i < 10; i++) {
            library.renamePublisherThenRead(publisherId);
        }
        long prefetchesBefore = metrics.snapshot().prefetchedPaths();
        // One flush, at commit. A prefetch with AUTO flush mode would add a second.
        assertThat(queries.flushes(() -> library.renamePublisherThenRead(publisherId))).isEqualTo(1);
        assertThat(metrics.snapshot().prefetchedPaths()).isGreaterThan(prefetchesBefore);
    }

    @Test
    void singleRootChainPrefetchesTheLazyParentAndThePathUnderIt() {
        long id = library.firstAuthorId();
        // Author by id, its books, then one reviews load per book (3 books).
        for (int i = 0; i < 10; i++) {
            assertThat(queries.count(() -> library.oneAuthorReviewCount(id))).isEqualTo(1 + 1 + 3);
        }
        // One owner can never justify prefetching books on its own, but books then books.reviews
        // (two collections, so two queries) replaces four lazy loads.
        assertThat(queries.count(() -> library.oneAuthorReviewCount(id))).isEqualTo(1 + 2);
        assertThat(library.oneAuthorReviewCount(id)).isEqualTo(3 * 2);
    }

    @Test
    void singleRootChainToAToOneIsOneJoin() {
        long id = library.firstAuthorId();
        for (int i = 0; i < 10; i++) {
            assertThat(queries.count(() -> library.oneAuthorEditorNames(id))).isEqualTo(1 + 1 + 3);
        }
        assertThat(queries.count(() -> library.oneAuthorEditorNames(id))).isEqualTo(1 + 1);
    }
}
