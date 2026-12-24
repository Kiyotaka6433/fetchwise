package io.fetchwise;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.fetchwise.Proof.Attempt;
import io.fetchwise.it.Fixture;
import io.fetchwise.it.Fixture.Library;
import io.fetchwise.it.Fixture.Loops;
import io.fetchwise.it.Fixture.PublisherRepository;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.hibernate.Version;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Requests are replayed through MockMvc here; the bench module replays them over HTTP on real applications. */
@SpringBootTest(classes = Fixture.App.class, properties = {
        "fetchwise.mode=OBSERVE",
        "fetchwise.prove=true",
        "spring.datasource.url=jdbc:h2:mem:proof;DB_CLOSE_DELAY=-1",
        "spring.jpa.open-in-view=false"})
class ProofTest {

    private static boolean seeded;

    @Autowired Library library;
    @Autowired Loops loops;
    @Autowired PublisherRepository publishers;
    @Autowired Fixture.PlayRepository plays;
    @Autowired EntityManagerFactory emf;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired FetchwiseReport report;

    private final AtomicInteger served = new AtomicInteger();
    private MockMvc mvc;
    private Prover prover;

    @RestController
    class Pages {
        private int visits;

        @GetMapping("/books") String books() { return "" + library.bookCounts(); }
        @PostMapping("/books") String booksByPost() { return "" + library.bookCounts(); }
        @GetMapping("/names") String names() { return "" + library.names(); }
        @GetMapping("/queried") String queried() {
            return "" + loops.booksOfQueriedAuthors();
        }
        @GetMapping("/found") String found() {
            loops.findEachPublisher();
            return "done";
        }
        @GetMapping("/plays") String plays() { return plays(4); }
        @GetMapping("/all-plays") String allPlays() { return plays(100); }
        private String plays(int size) {
            return new org.springframework.transaction.support.TransactionTemplate(transactions).execute(tx ->
                    plays.findAllByOrderById(org.springframework.data.domain.Pageable.ofSize(size)).stream()
                            .map(p -> "" + p.sponsorCount()).toList().toString());
        }
        @GetMapping("/publishers") String publishers() {
            return new org.springframework.transaction.support.TransactionTemplate(transactions).execute(tx ->
                    plays.findAllByOrderById(org.springframework.data.domain.Pageable.ofSize(4)).stream()
                            .map(p -> p.sponsorCount() + p.directorName()).toList().toString());
        }
        @GetMapping("/page") String page() { return "" + library.pagedBookCounts(0, 2); }
        @GetMapping("/reviews") String reviews() { return "" + library.reviewCounts(); }
        @GetMapping("/same") void same() { loops.sameQuery(6); }
        @GetMapping("/each") String each() { return "" + loops.oneByOne(5); }
        @GetMapping("/counted") String counted() { return library.bookCounts() + " visit " + visits++; }
        @GetMapping("/growing") String growing() {
            int sum = library.bookCounts();
            for (int i = 0; i < visits; i++) {
                library.names();
            }
            visits++;
            return "" + sum;
        }
        @GetMapping("/writes") String writes() {
            library.renamePublisherThenRead(library.firstPublisherId());
            return "1";
        }
        /** Answered from memory from the second time on, as with {@code @Cacheable}. */
        @GetMapping("/cached") String cached() {
            return visits++ == 0 ? "" + library.bookCounts() : "36";
        }
        /** Writes only from the second time on, so the first request doesn't show that it can write. */
        @GetMapping("/writes-later") String writesLater() {
            int sum = library.bookCounts();
            if (visits++ > 0) {
                loops.writes();
            }
            return "" + sum;
        }
    }

    @BeforeEach
    void start() {
        if (!seeded) {
            library.seed(12, 3, 2);
            library.seedPlays(8, 3);
            seeded = true;
        }
        report.reset();
        prover = new Prover(report, emf, 1, (sample, header, value) -> {
            served.incrementAndGet();
            MockHttpServletRequestBuilder request = get(sample.uri()).header(header, value);
            sample.headers().forEach((name, values) -> request.header(name, values.toArray()));
            MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
            return new Prover.Response(response.getStatus(), response.getContentAsByteArray());
        }, Runnable::run);
        mvc = MockMvcBuilders.standaloneSetup(new Pages()).addFilters(new ProofFilter(prover, r -> true)).build();
    }

    private Proof proofOf(String path) throws Exception {
        mvc.perform(get(path));
        assertThat(report.proofs()).hasSize(1);
        return report.proofs().get(0);
    }

    private static Attempt with(Proof proof, String... changes) {
        return proof.attempts().stream().filter(a -> a.changes().size() == changes.length
                        && List.of(changes).stream().allMatch(c -> a.changes().stream().anyMatch(x -> x.contains(c))))
                .findFirst().orElseThrow(() -> new AssertionError("not tried: " + List.of(changes) + " in " + proof));
    }

    @Test
    void theFixIsTriedOnTheSameRequest() throws Exception {
        Proof proof = proofOf("/books");
        assertThat(proof.endpoint()).isEqualTo("GET /books");
        assertThat(proof.asItIs()).isEqualTo(new Proof.Run(1 + 12, 12 + 36));
        assertThat(with(proof, "@EntityGraph(attributePaths = \"books\") on AuthorRepository.findAll").run())
                .isEqualTo(new Proof.Run(1, 12 + 36));
        assertThat(with(proof, "default_batch_fetch_size").run()).isEqualTo(new Proof.Run(2, 12 + 36));
        assertThat(proof.best().changes()).singleElement().asString().contains("@EntityGraph");
        assertThat(proof.best().rejected()).isNull();
        assertThat(proof.toString()).contains("GET /books", "13 queries", "1 query", "same response");
    }

    /** What is measured during a replay is not something the application's users did. */
    @Test
    void replaysAreNotInTheReport() throws Exception {
        proofOf("/books");
        assertThat(served.get()).isGreaterThan(3);
        assertThat(report.findings()).singleElement().satisfies(f -> assertThat(f.calls()).isEqualTo(1));
    }

    /** Two lists can't be joined, so neither change is enough alone, and both together are the best. */
    @Test
    void changesAreCombinedAndEachOneIsNeeded() throws Exception {
        Proof proof = proofOf("/reviews");
        assertThat(proof.asItIs().statements()).isEqualTo(1 + 12 + 36);
        assertThat(proof.best().changes()).hasSize(2);
        assertThat(proof.best().run().statements()).isEqualTo(1 + 3);
        assertThat(with(proof, "@EntityGraph").run().statements()).isEqualTo(1 + 36);
        assertThat(with(proof, "default_batch_fetch_size").run().statements()).isEqualTo(1 + 1 + 3);
    }

    /** Before 7.4 Hibernate loads every author with every book to cut a page of two out of them. */
    @Test
    void aFixThatLoadsTheWholeTableIsRejected() throws Exception {
        Proof proof = proofOf("/page");
        Attempt graph = with(proof, "@EntityGraph");
        assertThat(graph.run().statements()).isEqualTo(2);
        if (FetchwiseReport.limitsJoinedListsInSql(Version.getVersionString())) {
            assertThat(graph.rejected()).isNull();
        } else {
            assertThat(graph.rejected()).contains("loads 48 entities", "needs 8");
            assertThat(proof.best().changes()).singleElement().asString().contains("default_batch_fetch_size");
        }
    }

    /**
     * Hibernate 7.4 applies the limit to the joined rows when the list is inside an embeddable, and returns
     * two plays instead of four. The advice must not lead there, and the proof has to notice it.
     */
    @Test
    void aFixThatLosesRowsIsRejectedAndNotSuggested() throws Exception {
        Proof proof = proofOf("/plays");
        assertThat(with(proof, "@EntityGraph").rejected()).isNotNull();
        assertThat(proof.best().changes()).singleElement().asString().contains("default_batch_fetch_size");
        assertThat(report.findings()).singleElement().satisfies(f -> {
            assertThat(f.association()).isEqualTo("Play.cast.sponsors");
            assertThat(f.suggestion()).contains("default_batch_fetch_size").doesNotContain("@EntityGraph");
        });
    }

    @Test
    void lazyLoadsWithoutARepositoryAreTriedWithABatchSize() throws Exception {
        Proof proof = proofOf("/queried");
        assertThat(proof.best().changes()).singleElement().asString().contains("default_batch_fetch_size");
        assertThat(proof.best().run().statements()).isLessThan(proof.asItIs().statements());
        assertThat(proof.notTried()).isEmpty();
    }

    @Test
    void aLoopOfFindsIsNamedAsNotTried() throws Exception {
        Proof proof = proofOf("/found");
        assertThat(proof.attempts()).isEmpty();
        assertThat(proof.notTried()).singleElement().asString().contains("EntityManager query on");
    }

    /** An annotation is for every caller of the method, so one page can't recommend what breaks another. */
    @Test
    void aFixThatBreaksAnotherPageIsNoFixHere() throws Exception {
        mvc.perform(get("/all-plays"));
        assertThat(report.proofs()).singleElement()
                .satisfies(p -> assertThat(with(p, "@EntityGraph").rejected()).isNull());
        mvc.perform(get("/plays"));
        Proof all = report.proofs().stream().filter(p -> p.endpoint().equals("GET /all-plays")).findFirst().orElseThrow();
        assertThat(with(all, "@EntityGraph").rejected()).contains("GET /plays");
        assertThat(all.best().changes()).singleElement().asString().contains("default_batch_fetch_size");
        assertThat(all.attempts().get(0)).isSameAs(all.best());
    }

    /** The to-one part of a graph is still worth trying when its list is what breaks the page. */
    @Test
    void aGraphIsAlsoTriedWithoutTheListThatBreaksIt() throws Exception {
        Proof proof = proofOf("/publishers");
        assertThat(with(proof, "@EntityGraph(attributePaths = {\"cast.sponsors\", \"director\"})").rejected()).isNotNull();
        assertThat(with(proof, "@EntityGraph(attributePaths = \"director\")").rejected()).isNull();
        assertThat(proof.best().changes()).hasSize(2)
                .anyMatch(c -> c.contains("(attributePaths = \"director\")")).anyMatch(c -> c.contains("batch_fetch"));
        assertThat(report.findings()).noneMatch(f -> f.suggestion().contains("@EntityGraph(attributePaths = \"cast.sponsors\")"));
    }

    @Test
    void whatWasProvenStaysWhenALaterRequestProvesNothing() {
        Attempt best = new Attempt(List.of("a batch size"), new Proof.Run(2, 5), null);
        report.addProof(new Proof("GET /x", new Proof.Run(7, 5), List.of(best), best, List.of(), List.of(), false, null));
        report.addProof(new Proof("GET /x", new Proof.Run(9, 5), List.of(), null, List.of(), List.of(), false, "a cache"));
        assertThat(report.proofs()).singleElement().satisfies(p -> assertThat(p.best()).isNotNull());
    }

    @Test
    void theSameQueryIsTriedOnce() throws Exception {
        Proof proof = proofOf("/same");
        assertThat(proof.asItIs().statements()).isEqualTo(6);
        assertThat(proof.best().run().statements()).isEqualTo(1);
        assertThat(proof.best().changes()).singleElement().asString()
                .contains("PublisherRepository.countByNameStartingWith", "once");
    }

    @Test
    void whatCantBeTriedIsSaid() throws Exception {
        Proof proof = proofOf("/each");
        assertThat(proof.attempts()).isEmpty();
        assertThat(proof.best()).isNull();
        assertThat(proof.notTried()).singleElement().asString().contains("PublisherRepository.findById");
        assertThat(served).hasValue(0);
    }

    @Test
    void aResponseThatChangesByItselfIsNotCompared() throws Exception {
        Proof proof = proofOf("/counted");
        assertThat(proof.best().run().statements()).isEqualTo(1);
        assertThat(proof.responseVaries()).isTrue();
        assertThat(proof.toString()).doesNotContain("same response").contains("differs from one call to the next");
    }

    @Test
    void aRequestThatDoesSomethingElseEachTimeProvesNothing() throws Exception {
        Proof proof = proofOf("/growing");
        assertThat(proof.best()).isNull();
        assertThat(proof.problem()).contains("did not run the same number of queries");
    }

    /** The other callers of the method get the graph too, needed or not. */
    @Test
    void namesTheCallersThatWouldLoadItForNothing() throws Exception {
        mvc.perform(get("/names"));
        assertThat(report.proofs()).isEmpty();
        Proof proof = proofOf("/books");
        assertThat(proof.alsoAffects()).singleElement().asString().contains("GET /names", "Author.books");
    }

    @Test
    void onlyReadingRequestsAreReplayed() throws Exception {
        mvc.perform(post("/books"));
        mvc.perform(get("/writes"));
        assertThat(report.findings()).isNotEmpty();
        assertThat(report.proofs()).isEmpty();
        assertThat(served).hasValue(0);
    }

    @Test
    void aReplayThatWantsToWriteIsStopped() throws Exception {
        long publishersBefore = publishers.count();
        Proof proof = proofOf("/writes-later");
        assertThat(publishers.count()).isEqualTo(publishersBefore);
        assertThat(publishers.countByNameStartingWith("x")).isZero();
        assertThat(proof.best()).isNull();
        assertThat(proof.problem()).contains("write");
    }

    /** Findings can overlap, so their queries may add up to more than the request ran. */
    @Test
    void overlappingFindingsAreNoCache() {
        Watch watch = Watch.start();
        try {
            for (int i = 0; i < 9; i++) {
                Watch.saw(new FetchwiseReport.Key("AuthorRepository.findAll", "Pages.books", "GET /books?" + i, "Author",
                        "books", 1, false, false), 12);
            }
            watch.statements = 13;
        } finally {
            Watch.stop();
        }
        prover.offer(new Prover.Sample("/books", java.util.Map.of(), "localhost", 80), watch);
        assertThat(report.proofs()).singleElement().satisfies(p -> assertThat(p.problem()).isNull());
    }

    @Test
    void aCachedPageHasNothingToProve() throws Exception {
        Proof proof = proofOf("/cached");
        assertThat(proof.attempts()).isEmpty();
        assertThat(proof.problem()).contains("cache");
        assertThat(served).hasValue(1);
    }

    /** A list mapped with {@code @OrderBy} sorts the whole result once it is joined. */
    @Test
    void anotherOrderIsToldFromOtherContent() {
        Prover.Response page = response(200, "Ann, Bob");
        assertThat(Prover.difference(page, response(200, "Ann, Bob"))).isNull();
        assertThat(Prover.difference(page, response(200, "Bob, Ann"))).contains("different order");
        assertThat(Prover.difference(page, response(200, "Ann, Eve"))).isEqualTo("changes the response");
        assertThat(Prover.difference(page, response(500, "Ann, Bob"))).contains("500");
    }

    private static Prover.Response response(int status, String body) {
        return new Prover.Response(status, body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void theBestComesFirstAndTheRejectedLast() throws Exception {
        Proof proof = proofOf("/page");
        assertThat(proof.attempts().get(0)).isSameAs(proof.best());
        assertThat(proof.attempts()).extracting(a -> a.rejected() != null).isSorted();
    }

    @Test
    void aGuessedHeaderSwitchesNothingOn() throws Exception {
        mvc.perform(get("/books").header(ProofFilter.HEADER, "0-guess"));
        assertThat(report.findings()).singleElement().satisfies(f -> assertThat(f.calls()).isEqualTo(1));
    }

    @Test
    void anEndpointIsProvenAgainOnlyForAClearlyWorseRequest() throws Exception {
        proofOf("/books");
        int before = served.get();
        mvc.perform(get("/books"));
        assertThat(served).hasValue(before);
    }
}
