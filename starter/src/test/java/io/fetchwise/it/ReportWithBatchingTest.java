package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.FetchwiseReport;
import io.fetchwise.it.Fixture.Library;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** With batch fetching on, ten lazy collections cost one query, so there is nothing left to report. */
@SpringBootTest(classes = Fixture.App.class, properties = {
        "fetchwise.mode=OBSERVE",
        "spring.jpa.properties.hibernate.default_batch_fetch_size=16",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.open-in-view=false"})
class ReportWithBatchingTest {

    @Autowired Library library;
    @Autowired FetchwiseReport report;

    @Test
    void queriesAreCountedAfterBatching() {
        library.seed(10, 3, 2);
        library.bookCounts();
        assertThat(report.findings()).isEmpty();
        library.reviewCounts(); // 30 review lists, so two batches
        assertThat(report.findings()).singleElement().satisfies(f -> {
            assertThat(f.association()).isEqualTo("Author.books.reviews");
            assertThat(f.extraQueries()).isEqualTo(2);
            assertThat(f.avoidableQueries()).isEqualTo(1);
        });
    }
}
