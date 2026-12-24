package io.fetchwise.eager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import io.fetchwise.FetchwiseReport;
import io.fetchwise.FetchwiseReport.Finding;
import io.fetchwise.FetchwiseReport.Kind;
import io.fetchwise.eager.EagerFixture.Clinic;
import io.fetchwise.eager.EagerFixture.OwnerRepository;
import jakarta.persistence.EntityManagerFactory;
import java.util.function.IntSupplier;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

/** OBSERVE mode also reports the N+1 that EAGER mappings cause inside the repository call. */
@SpringBootTest(classes = EagerFixture.App.class, properties = {
        "fetchwise.mode=OBSERVE",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.open-in-view=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class EagerReportTest {

    @Autowired Clinic clinic;
    @Autowired OwnerRepository owners;
    @Autowired EntityManagerFactory emf;
    @Autowired FetchwiseReport report;

    @BeforeEach
    void seed() {
        clinic.seed(10, 2, 3);
        report.reset();
    }

    private long statements(IntSupplier block) {
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        long before = stats.getPrepareStatementCount();
        block.getAsInt();
        return stats.getPrepareStatementCount() - before;
    }

    @Test
    void anEagerListOfAQueryWithoutARepositoryIsReported() {
        clinic.petCountWithoutARepository();
        assertThat(report.findings()).singleElement().satisfies(f -> {
            assertThat(f.kind()).isEqualTo(Kind.REPEATED_SQL);
            assertThat(f.repositoryMethod()).startsWith("EAGER loading of ");
            assertThat(f.calledFrom()).startsWith("EagerFixture$Clinic.petCountWithoutARepository:");
            assertThat(f.extraQueries()).isEqualTo(10);
        });
    }

    @Test
    void anEagerListLoadedOnePieceAtATimeIsReported() {
        long ran = 0;
        for (int i = 0; i < 4; i++) {
            ran += statements(clinic::petCount);
        }
        assertThat(ran).isEqualTo(4 * (1 + 10));
        assertThat(report.findings()).singleElement().satisfies(f -> {
            assertThat(f.kind()).isEqualTo(Kind.EAGER_ASSOCIATION);
            assertThat(f.repositoryMethod()).isEqualTo("OwnerRepository.findAll");
            assertThat(f.calledFrom()).isEqualTo("EagerFixture$Clinic.petCount");
            assertThat(f.association()).isEqualTo("Owner.pets");
            assertThat(f.calls()).isEqualTo(4);
            assertThat(f.affectedCalls()).isEqualTo(4);
            assertThat(f.extraQueries()).isEqualTo(40);
            assertThat(f.avoidableQueries()).isEqualTo(36);
            assertThat(f.suggestion()).contains("@EntityGraph(attributePaths = \"pets\")", "LAZY");
        });
        assertThat(report.toString()).contains("EAGER", "Owner.pets").doesNotContain("no N+1");
    }

    @Test
    void anEagerToOneCountsOneQueryPerDistinctTarget() {
        assertThat(statements(clinic::typeNames)).isEqualTo(1 + 3);
        assertThat(report.findings()).extracting(Finding::association, Finding::extraQueries, Finding::avoidableQueries)
                .containsExactly(tuple("Pet.type", 3L, 2L));
    }

    @Test
    void takingTheSuggestionRemovesTheFinding() {
        assertThat(statements(clinic::petCountWithTheSuggestedFix)).isEqualTo(1);
        assertThat(clinic.petCountWithTheSuggestedFix()).isEqualTo(clinic.petCount());
        assertThat(report.findings()).extracting(Finding::repositoryMethod).containsExactly("OwnerRepository.findAll");
    }

    @Test
    void anEagerListJoinedIntoTheQueryIsNoFinding() {
        for (int i = 0; i < 4; i++) {
            clinic.firstOwnerPetCount();
        }
        assertThat(report.findings()).isEmpty();
    }

    @Test
    void aCallWithoutATransactionIsCheckedToo() {
        assertThat(statements(() -> owners.findAll().size())).isEqualTo(1 + 10);
        assertThat(report.findings()).extracting(Finding::kind, Finding::association, Finding::calledFrom)
                .containsExactly(tuple(Kind.EAGER_ASSOCIATION, "Owner.pets", "EagerReportTest.aCallWithoutATransactionIsCheckedToo"));
    }
}
