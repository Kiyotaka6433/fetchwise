package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.context.CallContext;
import io.fetchwise.it.Fixture.AuthorRepository;
import io.fetchwise.it.Fixture.Library;
import io.fetchwise.outside.ThirdPartyHelper;
import io.fetchwise.predict.Predictor;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.support.TransactionTemplate;

/** With no property set, application code is whatever sits under the {@code @SpringBootApplication} package. */
@SpringBootTest(classes = {Fixture.App.class, ApplicationPackagesTest.Recording.class}, properties = {
        "fetchwise.mode=OBSERVE", "spring.datasource.url=jdbc:h2:mem:packages;DB_CLOSE_DELAY=-1"})
class ApplicationPackagesTest {

    static final Set<String> CALL_SITES = ConcurrentHashMap.newKeySet();

    @TestConfiguration
    static class Recording {
        @Bean
        Predictor recordingPredictor() {
            return new Predictor() {
                @Override public double probability(CallContext context, String path) { return 0; }
                @Override public long observations(CallContext context, String path) { return 0; }
                @Override public void update(CallContext context, String path, boolean used) {
                    CALL_SITES.add(context.callSite());
                }
            };
        }
    }

    @Autowired Library library;
    @Autowired AuthorRepository authors;
    @Autowired TransactionTemplate transactions;

    @Test
    void codeOutsideTheBootPackagesIsNotACallSite() {
        library.seed(2, 1, 0);
        CALL_SITES.clear();
        transactions.executeWithoutResult(status -> ThirdPartyHelper.loadAll(authors));
        // The prefix fallback would have named ThirdPartyHelper: it is in no framework's namespace.
        assertThat(CALL_SITES).singleElement().asString()
                .contains("findAll@ApplicationPackagesTest.").doesNotContain("ThirdPartyHelper");
    }
}
