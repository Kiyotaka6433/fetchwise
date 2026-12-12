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
    private final double confidence;

    public DecisionRule(double wasteCost, int lazyBatchSize) {
        this(wasteCost, lazyBatchSize, 0);
    }

    /**
     * @param confidence standard deviations subtracted from the estimate before the rule is applied; 0
     *                   uses the estimate as is
     */
    public DecisionRule(double wasteCost, int lazyBatchSize, double confidence) {
        this.wasteCost = wasteCost;
        this.lazyBatchSize = Math.max(1, lazyBatchSize);
        this.confidence = confidence;
    }

    /**
     * A pessimistic use rate: the estimate minus {@code confidence} standard errors of a rate seen over
     * {@code labels} labels (plus the prior's two). A prefetched path stops producing labels, except on
     * exploration calls, so it is only worth committing to one when the evidence clears break-even with
     * room to spare. A path left lazy keeps producing labels, so erring towards lazy corrects itself.
     */
    public double lowerBound(double p, long labels) {
        double se = Math.sqrt(p * (1 - p) / (labels + 2.0));
        return Math.max(0, p - confidence * se);
    }

    /** @param loads loads walking the path lazily would take without batching (AssociationPath#lazyLoads) */
    public boolean shouldPrefetch(double p, int loads) {
        double lazyQueries = Math.ceil(loads / (double) lazyBatchSize);
        return p * lazyQueries > 1 + (1 - p) * wasteCost;
    }

    /**
     * A chain prefetch loads a lazy parent and the path under it in one query. If the path is used,
     * lazy loading would have cost the parent's loads plus the path's loads for the parent's targets.
     *
     * @param parentLoads loads walking the parent path lazily would take
     * @param childLoads expected loads for the path itself (a mean, see FanoutStats)
     * @param statements statements the chain prefetch runs (see Prefetcher#chainStatements)
     */
    public boolean shouldPrefetchChain(double p, int parentLoads, double childLoads, int statements) {
        double lazyQueries = Math.ceil(parentLoads / (double) lazyBatchSize)
                + Math.ceil(childLoads / lazyBatchSize);
        return p * lazyQueries > statements * (1 + (1 - p) * wasteCost);
    }

    public int lazyBatchSize() {
        return lazyBatchSize;
    }
}
