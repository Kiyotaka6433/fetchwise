package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.fetchwise.FailOnNPlusOne;
import io.fetchwise.FetchwiseReport;
import io.fetchwise.it.Fixture.Library;
import io.fetchwise.it.Fixture.Loops;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestExecutionListener;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs sample test classes through Spring's own test callbacks, as JUnit would. The samples have no
 * {@code @Test} methods, so JUnit itself leaves them alone.
 */
class FailOnNPlusOneTest {

    private static final String DB = "spring.datasource.url=jdbc:h2:mem:failing;DB_CLOSE_DELAY=-1";

    @SpringBootTest(classes = Fixture.App.class, properties = DB)
    @FailOnNPlusOne
    static class Strict {
        @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager em;
        @Autowired Library library;
        @Autowired Loops loops;
        @Autowired Fixture.PublisherRepository publishers;
        @Autowired FetchwiseReport report;
        @Autowired PlatformTransactionManager transactions;

        void seed() { library.seed(4, 2, 0); }
        void association() { library.bookCounts(); }
        void loop() { loops.oneByOne(3); }
        void loopWithoutARepository() { loops.findEachPublisher(); }
        void lazyLoadsWithoutARepository() { loops.booksOfQueriedAuthors(); }
        void lazyLoadsOfAQueryInTheTestItself() {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> em.createQuery("select a from Author a",
                    Fixture.Author.class).getResultList().forEach(a -> a.getBooks().size()));
            assertThat(report.findings()).hasSize(1);
        }
        void findsInTheTestItself() {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                for (long id = 1; id < 5; id++) {
                    em.find(Fixture.Publisher.class, id);
                }
            });
            assertThat(report.findings()).hasSize(1);
        }
        void clean() { library.names(); }
        void fixed() { library.bookCountsWithTheSuggestedFix(); }
        void failsByItself() {
            library.bookCounts();
            throw new IllegalArgumentException("its own failure");
        }

        void loopInTheTestItself() {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                for (int i = 0; i < 4; i++) {
                    publishers.countByNameStartingWith("p" + i);
                }
            });
            assertThat(report.findings()).hasSize(1);
        }

        /** Like a server that still closes its session while the client already has the answer. */
        void sessionThatEndsALittleLater() throws InterruptedException {
            CountDownLatch answered = new CountDownLatch(1);
            new Thread(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                library.bookCounts();
                answered.countDown();
                pause();
            })).start();
            answered.await();
        }

        private static void pause() {
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Transactional
    static class InATransaction extends Strict {
        // Declared here, because a class's @Transactional does not cover methods it inherits.
        @Override void association() {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            super.association();
        }
        @Override void clean() { super.clean(); }
    }

    /** A class with listeners of its own must not lose the check. */
    @TestExecutionListeners(listeners = OwnListeners.Nothing.class,
            mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
    static class OwnListeners extends Strict {
        static class Nothing implements TestExecutionListener {
        }
    }

    @FailOnNPlusOne(allow = "Author.books")
    static class AllowsAssociation extends Strict {
    }

    @FailOnNPlusOne(allow = "Fixture$Loops.findEachPublisher")
    static class AllowsCallerWithoutARepository extends Strict {
    }

    @FailOnNPlusOne(allow = "Fixture$Loops.oneByOne")
    static class AllowsCaller extends Strict {
    }

    @SpringBootTest(classes = Fixture.App.class, properties = {DB, "fetchwise.enabled=false"})
    @FailOnNPlusOne
    static class SwitchedOff {
        void anything() { }
    }

    @SpringBootTest(classes = Fixture.App.class, properties = DB)
    static class NotAnnotated {
        @Autowired Library library;
        void association() { library.bookCounts(); }
    }

    @Test
    void failsOnBothKindsAndSaysWhatToDo() {
        run(Strict.class, "seed");
        assertThatThrownBy(() -> run(Strict.class, "association")).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("N+1", "Author.books", "@EntityGraph", "allow");
        assertThatThrownBy(() -> run(Strict.class, "loop")).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("PublisherRepository.findById", "findAllById");
        assertThatThrownBy(() -> run(Strict.class, "sessionThatEndsALittleLater")).isInstanceOf(AssertionError.class)
                .hasMessageContaining("Author.books");
        // The tests before it must not count against a clean one.
        run(Strict.class, "clean");
        run(Strict.class, "fixed");
    }

    @Test
    void failsOnLoopsWithoutARepositoryUnlessTheTestRunsThemItself() {
        run(Strict.class, "seed");
        assertThatThrownBy(() -> run(Strict.class, "loopWithoutARepository")).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("EntityManager query on", "Fixture$Loops.findEachPublisher");
        assertThatThrownBy(() -> run(Strict.class, "lazyLoadsWithoutARepository")).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("Lazy loading of", "Fixture$Loops");
        run(Strict.class, "findsInTheTestItself");
        run(Strict.class, "lazyLoadsOfAQueryInTheTestItself");
        run(AllowsCallerWithoutARepository.class, "loopWithoutARepository");
    }

    @Test
    void looksAfterTheTestsOwnTransactionHasEnded() {
        run(Strict.class, "seed");
        assertThatThrownBy(() -> run(InATransaction.class, "association")).isInstanceOf(AssertionError.class)
                .hasMessageContaining("Author.books");
        run(InATransaction.class, "clean");
    }

    @Test
    void worksNextToOtherListeners() {
        run(Strict.class, "seed");
        assertThatThrownBy(() -> run(OwnListeners.class, "association")).isInstanceOf(AssertionError.class);
    }

    @Test
    void acceptsWhatIsAllowedByNameAndNothingElse() {
        run(Strict.class, "seed");
        run(AllowsAssociation.class, "association");
        assertThatThrownBy(() -> run(AllowsAssociation.class, "loop")).isInstanceOf(AssertionError.class);
        run(AllowsCaller.class, "loop");
        assertThatThrownBy(() -> run(AllowsCaller.class, "association")).isInstanceOf(AssertionError.class);
    }

    @Test
    void leavesOtherFailuresAndTheTestsOwnLoopsAlone() {
        run(Strict.class, "seed");
        assertThatThrownBy(() -> run(Strict.class, "failsByItself")).isInstanceOf(IllegalArgumentException.class);
        run(Strict.class, "loopInTheTestItself");
        run(NotAnnotated.class, "association");
    }

    @Test
    void saysSoWhenItCannotLook() {
        assertThatThrownBy(() -> run(SwitchedOff.class, "anything")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no active fetchwise");
    }

    private static void run(Class<?> type, String name) {
        SampleRunner.run(type, name);
    }
}
