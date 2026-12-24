package io.fetchwise;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.it.Fixture;
import io.fetchwise.it.Fixture.Library;
import io.fetchwise.it.Fixture.Loops;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * A trial must do what the changed code would do, not something like it. So the SQL of a method with a
 * graph switched on is compared with the SQL of the same method that has the annotation.
 */
@SpringBootTest(classes = Fixture.App.class, properties = {
        "fetchwise.mode=OBSERVE",
        "fetchwise.prove=true",
        "spring.datasource.url=jdbc:h2:mem:trial;DB_CLOSE_DELAY=-1",
        "spring.jpa.properties.hibernate.session_factory.statement_inspector=io.fetchwise.TrialTest$Sql",
        "spring.jpa.open-in-view=false"})
class TrialTest {

    /** Public because Hibernate creates it by name. */
    public static final class Sql implements StatementInspector {
        static final List<String> SEEN = new ArrayList<>();

        @Override
        public String inspect(String sql) {
            SEEN.add(sql);
            return sql;
        }
    }

    private static boolean seeded;

    @Autowired Library library;
    @Autowired Loops loops;

    @BeforeEach
    void seed() {
        if (!seeded) {
            library.seed(10, 3, 2);
            seeded = true;
        }
    }

    private static List<String> sql(Trial trial, Runnable work) {
        Sql.SEEN.clear();
        if (trial == null) {
            work.run();
        } else {
            trial.run(work);
        }
        return List.copyOf(Sql.SEEN);
    }

    private static Trial graph(String repositoryMethod, String entity, String... paths) {
        return new Trial(Map.of(repositoryMethod, new Trial.Graph(entity, Set.of(paths))), 0, Set.of());
    }

    @Test
    void aGraphOnAnInheritedMethodRunsTheSqlOfTheAnnotation() {
        List<String> annotated = sql(null, library::bookCountsWithTheSuggestedFix);
        assertThat(annotated).hasSize(1);
        assertThat(sql(graph("AuthorRepository.findAll", "Author", "books"), library::bookCounts)).isEqualTo(annotated);
    }

    @Test
    void aGraphOnFindById() {
        long id = library.firstAuthorId();
        assertThat(sql(null, () -> library.oneAuthorReviewCount(id))).hasSize(2 + 3);
        assertThat(sql(graph("AuthorRepository.findById", "Author", "books"), () -> library.oneAuthorReviewCount(id)))
                .hasSize(1 + 3);
        assertThat(sql(graph("AuthorRepository.findById", "Author", "books.editor"), () -> library.oneAuthorEditorNames(id)))
                .hasSize(1);
    }

    @Test
    void aGraphOnADerivedAndPagedQueryLeavesTheCountQueryAlone() {
        assertThat(sql(null, () -> library.pagedBookCounts(0, 5))).hasSize(1 + 5 + 1);
        List<String> tried = sql(graph("AuthorRepository.findAllBy", "Author", "books"), () -> library.pagedBookCounts(0, 5));
        assertThat(tried).hasSize(2);
        assertThat(tried).filteredOn(s -> s.contains("count(")).singleElement().asString().doesNotContain("join");
    }

    @Test
    void aBatchSizeForOneSession() {
        assertThat(sql(null, library::bookCounts)).hasSize(1 + 10);
        assertThat(sql(new Trial(Map.of(), 16, Set.of()), library::bookCounts)).hasSize(2);
        assertThat(sql(new Trial(Map.of(), 16, Set.of()), library::authorNameLengths)).hasSize(2);
        assertThat(sql(null, library::bookCounts)).hasSize(1 + 10);
    }

    @Test
    void theSameQueryRunOnce() {
        assertThat(sql(null, () -> loops.sameQuery(6))).hasSize(6);
        assertThat(sql(new Trial(Map.of(), 0, Set.of("PublisherRepository.countByNameStartingWith")), () -> loops.sameQuery(6)))
                .hasSize(1);
        assertThat(sql(new Trial(Map.of(), 0, Set.of("PublisherRepository.countByNameStartingWith")), loops::threeSeparateLines))
                .hasSize(3);
    }

    /** Nothing may stay switched on for the next piece of work on this thread. */
    @Test
    void aTrialEndsWithItsWork() {
        graph("AuthorRepository.findAll", "Author", "books").run(library::bookCounts);
        assertThat(sql(null, library::bookCounts)).hasSize(1 + 10);
    }
}
