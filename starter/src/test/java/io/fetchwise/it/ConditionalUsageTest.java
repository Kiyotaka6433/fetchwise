package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.FetchwiseProperties;
import io.fetchwise.it.Fixture.Library;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Two callers share one repository call site: {@code bookCounts()} reads each author's books,
 * {@code names()} does not. Counting per call site sees a 50 % use rate and prefetches for both. The
 * learned model also sees the calling method, so it prefetches only for {@code bookCounts()}.
 */
class ConditionalUsageTest {

    abstract static class Base {
        @Autowired Library library;
        @Autowired EntityManagerFactory emf;
        @Autowired FetchwiseProperties properties;
        QueryCounter queries;

        @BeforeEach
        void seedAndTrain() {
            library.seed(10, 3, 0);
            queries = new QueryCounter(emf);
            for (int i = 0; i < 60; i++) {
                library.bookCounts();
                library.names();
            }
            properties.setExploration(0); // measure without random lazy calls
        }
    }

    @Nested
    @SpringBootTest(classes = Fixture.App.class, properties = {
            "fetchwise.mode=COUNTING", "fetchwise.exploration=0.3", "fetchwise.seed=42",
            "spring.jpa.properties.hibernate.generate_statistics=true", "spring.jpa.open-in-view=false"})
    class Counting extends Base {
        @Test
        void prefetchesForBothCallers() {
            assertThat(queries.count(library::bookCounts)).isEqualTo(2);
            assertThat(queries.count(library::names)).as("wasted prefetch").isEqualTo(2);
        }
    }

    /** The endpoint doesn't tell the two callers apart here, so counting per endpoint doesn't help either. */
    @Nested
    @SpringBootTest(classes = Fixture.App.class, properties = {
            "fetchwise.mode=COUNTING_ENDPOINT", "fetchwise.exploration=0.3", "fetchwise.seed=42",
            "spring.jpa.properties.hibernate.generate_statistics=true", "spring.jpa.open-in-view=false"})
    class CountingPerEndpoint extends Base {
        @Test
        void prefetchesForBothCallers() {
            assertThat(queries.count(library::bookCounts)).isEqualTo(2);
            assertThat(queries.count(library::names)).as("wasted prefetch").isEqualTo(2);
        }
    }

    @Nested
    @SpringBootTest(classes = Fixture.App.class, properties = {
            "fetchwise.mode=LEARNED", "fetchwise.exploration=0.3", "fetchwise.seed=42",
            "spring.jpa.properties.hibernate.generate_statistics=true", "spring.jpa.open-in-view=false"})
    class Learned extends Base {
        @Test
        void prefetchesOnlyForTheCallerThatReadsBooks() {
            assertThat(queries.count(library::bookCounts)).isEqualTo(2);
            assertThat(queries.count(library::names)).isEqualTo(1);
        }
    }
}
