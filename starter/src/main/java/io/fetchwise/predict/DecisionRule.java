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

    /**
     * A chain prefetch loads a lazy parent and the path under it in one query. If the path is used,
     * lazy loading would have cost the parent's loads plus the path's loads for the parent's targets.
     *
     * @param parentOwners entities the parent path would be loaded for
     * @param childOwners expected entities the path itself would be loaded for (a mean, see FanoutStats)
     * @param statements statements the chain prefetch runs (see Prefetcher#chainStatements)
     */
    public boolean shouldPrefetchChain(double p, int parentOwners, double childOwners, int statements) {
        double lazyQueries = Math.ceil(parentOwners / (double) lazyBatchSize)
                + Math.ceil(childOwners / lazyBatchSize);
        return p * lazyQueries > statements * (1 + (1 - p) * wasteCost);
    }

    public int lazyBatchSize() {
        return lazyBatchSize;
    }
}
