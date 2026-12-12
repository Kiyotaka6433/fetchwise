package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.FetchwiseMetrics;
import io.fetchwise.context.CallContext;
import io.fetchwise.it.Fixture.Library;
import io.fetchwise.predict.Predictor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** Labelling runs on the request thread when the session ends, so it belongs in the overhead metric. */
@SpringBootTest(classes = {Fixture.App.class, OverheadTest.SlowLabels.class}, properties = {
        "fetchwise.mode=COUNTING", "fetchwise.exploration=0",
        "spring.datasource.url=jdbc:h2:mem:overhead;DB_CLOSE_DELAY=-1"})
class OverheadTest {

    static final long LABEL_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

    @TestConfiguration
    static class SlowLabels {
        @Bean
        Predictor slowPredictor() {
            return new Predictor() {
                @Override public double probability(CallContext context, String path) { return 0; }
                @Override public long observations(CallContext context, String path) { return 0; }
                @Override public void update(CallContext context, String path, boolean used) {
                    long end = System.nanoTime() + LABEL_NANOS;
                    while (System.nanoTime() < end) {
                        LockSupport.parkNanos(end - System.nanoTime());
                    }
                }
            };
        }
    }

    @Autowired Library library;
    @Autowired FetchwiseMetrics metrics;

    @Test
    void sessionEndLabellingCountsAsOverhead() {
        library.seed(2, 1, 0);
        FetchwiseMetrics.Snapshot before = metrics.snapshot();
        library.names();
        FetchwiseMetrics.Snapshot delta = metrics.snapshot().minus(before);
        assertThat(delta.labels()).isPositive();
        assertThat(delta.overheadNanos()).isGreaterThanOrEqualTo(delta.labels() * LABEL_NANOS);
    }
}
