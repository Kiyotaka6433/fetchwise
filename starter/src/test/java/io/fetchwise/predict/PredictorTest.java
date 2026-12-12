package io.fetchwise.predict;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.fetchwise.context.CallContext;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The decision rule and both predictors, without Spring or a database. */
class PredictorTest {

    private static final CallContext A = new CallContext("Repo.find@Service.a", "GET /a", List.of("endpoint=GET /a"));
    private static final CallContext B = new CallContext("Repo.find@Service.a", "GET /b", List.of("endpoint=GET /b"));

    @Test
    void oneOwnerNeverPaysForItsOwnPrefetch() {
        DecisionRule rule = new DecisionRule(1, 1);
        assertThat(rule.shouldPrefetch(1.0, 1)).isFalse();
        assertThat(rule.shouldPrefetch(0.5, 20)).isTrue();
    }

    @Test
    void batchFetchingRaisesTheBar() {
        DecisionRule rule = new DecisionRule(1, 16);
        // 20 owners lazily cost ceil(20/16) = 2 queries with batching, not 20.
        assertThat(rule.shouldPrefetch(0.5, 20)).isFalse();
        assertThat(rule.shouldPrefetch(0.9, 20)).isTrue();
    }

    @Test
    void lowerBoundShrinksTowardsTheEstimateAsLabelsGrow() {
        DecisionRule rule = new DecisionRule(1, 1, 1.0);
        assertThat(rule.lowerBound(0.5, 0)).isCloseTo(0.5 - Math.sqrt(0.25 / 2), within(1e-9));
        assertThat(rule.lowerBound(0.5, 98)).isCloseTo(0.45, within(1e-9));
        assertThat(rule.lowerBound(0.01, 0)).isZero();
        assertThat(new DecisionRule(1, 1, 0).lowerBound(0.3, 5)).isEqualTo(0.3);
    }

    @Test
    void aChainPaysForItselfThroughTheFanOutUnderASingleParent() {
        DecisionRule rule = new DecisionRule(1, 1);
        // one article, ten comments: lazily 1 + 10 queries, the chain is 1 (to-one child) or 2 (collection).
        assertThat(rule.shouldPrefetchChain(0.9, 1, 10, 1)).isTrue();
        assertThat(rule.shouldPrefetchChain(0.9, 1, 10, 2)).isTrue();
        assertThat(rule.shouldPrefetchChain(0.05, 1, 10, 1)).isFalse();
        // no fan-out: one parent, one child is 2 lazy queries against a 2-query chain.
        assertThat(rule.shouldPrefetchChain(1.0, 1, 1, 2)).isFalse();
    }

    @Test
    void countingStartsAtThePriorAndCountsPerKey() {
        CountingPredictor shared = new CountingPredictor(false, 0.25);
        CountingPredictor perEndpoint = new CountingPredictor(true, 0.25);
        assertThat(shared.probability(A, "author")).isEqualTo(0.25);
        for (int i = 0; i < 8; i++) {
            shared.update(A, "author", true);
            perEndpoint.update(A, "author", true);
        }
        assertThat(shared.probability(A, "author")).isCloseTo(8.5 / 10, within(1e-9));
        assertThat(shared.probability(B, "author")).as("same call site, same key").isCloseTo(0.85, within(1e-9));
        assertThat(perEndpoint.probability(B, "author")).as("other endpoint, no labels").isEqualTo(0.25);
        assertThat(perEndpoint.observations(A, "author")).isEqualTo(8);
        assertThat(shared.probability(A, "tags")).isEqualTo(0.25);
    }

    @Test
    void learnedStartsAtThePriorAndSeparatesEndpointsAtOneCallSite() {
        LogisticPredictor model = new LogisticPredictor(0.25);
        assertThat(model.probability(A, "comments")).isCloseTo(0.25, within(1e-6));
        for (int i = 0; i < 200; i++) {
            model.update(A, "comments", true);
            model.update(B, "comments", false);
        }
        assertThat(model.probability(A, "comments")).isGreaterThan(0.8);
        assertThat(model.probability(B, "comments")).isLessThan(0.2);
        assertThat(model.observations(A, "comments")).isEqualTo(200);
        assertThat(model.observations(B, "comments")).isEqualTo(200);
    }

    @Test
    void keysFromClientControlledInputCannotGrowMemoryWithoutBound() {
        // The endpoint key includes query parameter names, which any client can make up.
        CountingPredictor predictor = new CountingPredictor(true, 0.25, 100);
        for (int i = 0; i < 10_000; i++) {
            predictor.update(new CallContext("repo.find@caller", "GET /x?p" + i, List.of()), "books", true);
        }
        assertThat(predictor.keys()).isLessThanOrEqualTo(100);
        // Known keys keep learning; a key that didn't fit has no labels, so it is never prefetched.
        CallContext known = new CallContext("repo.find@caller", "GET /x?p0", List.of());
        long before = predictor.observations(known, "books");
        predictor.update(known, "books", true);
        assertThat(predictor.observations(known, "books")).isEqualTo(before + 1);
        assertThat(predictor.observations(
                new CallContext("repo.find@caller", "GET /x?p9999", List.of()), "books")).isZero();
    }
}
