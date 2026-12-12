package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.FetchwiseMetrics;
import io.fetchwise.it.Fixture.Library;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Twenty books by one author need one lazy load for {@code book.author}, not twenty. Counting owners
 * instead of distinct targets makes a prefetch look twenty times as valuable as it is.
 */
@SpringBootTest(classes = Fixture.App.class, properties = {
        "fetchwise.mode=COUNTING", "fetchwise.exploration=0",
        "spring.datasource.url=jdbc:h2:mem:shared_target;DB_CLOSE_DELAY=-1",
        "spring.jpa.properties.hibernate.generate_statistics=true", "spring.jpa.open-in-view=false"})
class SharedTargetTest {

    @Autowired Library library;
    @Autowired EntityManagerFactory emf;
    @Autowired FetchwiseMetrics metrics;

    @Test
    void aToOneSharedByEveryOwnerIsOneLazyLoad() {
        library.seed(1, 20, 0);
        QueryCounter queries = new QueryCounter(emf);
        for (int i = 0; i < 30; i++) {
            assertThat(queries.count(library::authorNameLengths)).isEqualTo(2);
        }
        assertThat(metrics.snapshot().prefetchedPaths()).isZero();
    }
}
