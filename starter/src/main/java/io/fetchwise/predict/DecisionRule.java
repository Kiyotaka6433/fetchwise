package io.fetchwise.predict;

/**
 * Prefetch when the expected lazy cost beats the prefetch cost:
 * {@code p * L > 1 + (1 - p) * w}, where {@code L} is the queries lazy loading would fire if the
 * path is used, and {@code w} is the extra cost of an unused prefetch. Every predictor shares this
 * rule, so predictors differ only in how they estimate {@code p}.
 */
public final class DecisionRule {

    private final double wasteCost;
    private final int lazyBatchSize;

    public DecisionRule(double wasteCost, int lazyBatchSize) {
        this.wasteCost = wasteCost;
        this.lazyBatchSize = Math.max(1, lazyBatchSize);
    }

    /** @param owners entities the path would be loaded for (roots at depth 1) */
    public boolean shouldPrefetch(double p, int owners) {
        double lazyQueries = Math.ceil(owners / (double) lazyBatchSize);
        return p * lazyQueries > 1 + (1 - p) * wasteCost;
    }

    public int lazyBatchSize() {
        return lazyBatchSize;
    }
}
