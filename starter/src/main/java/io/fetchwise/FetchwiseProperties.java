package io.fetchwise;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings under {@code fetchwise.*}. */
@ConfigurationProperties("fetchwise")
public class FetchwiseProperties {

    /**
     * Which policy decides prefetches. The default is the per-endpoint counter: on both benchmark
     * apps it made the same savings as the learned model with less to go wrong.
     */
    private Mode mode = Mode.COUNTING_ENDPOINT;

    /** Fraction of calls that skip prefetching so prefetched paths keep getting labels. */
    private double exploration = 0.05;

    /** Deepest association path considered, counted in entity hops ({@code comments.author} is 2). */
    private int maxDepth = 2;

    /** Labels a (call site, path) needs before it may be prefetched. */
    private int minObservations = 3;

    /** Use rate assumed for a (call site, path) before it has labels; shared by every predictor. */
    private double prior = 0.25;

    /**
     * Standard errors subtracted from a predicted use rate before deciding. Prefetched paths stop
     * producing labels, so the decision is made on a pessimistic estimate.
     */
    private double confidence = 1.0;

    /** Cost of an unused prefetch, in query-equivalents, on top of the query itself. */
    private double wasteCost = 1.0;

    /**
     * Hibernate batch size that lazy loads would use; 0 means read {@code hibernate.default_batch_fetch_size}.
     */
    private int lazyBatchSize = 0;

    /** Seed for the exploration coin; 0 means non-deterministic. */
    private long seed = 0;

    /** Paths for {@link Mode#STATIC}, written as {@code EntityName.path}, e.g. {@code Article.comments}. */
    private List<String> staticPaths = new ArrayList<>();

    /**
     * Packages whose frames count as application code when finding call sites. Empty means Spring
     * Boot's auto-configuration packages (where {@code @SpringBootApplication} sits).
     */
    private List<String> applicationPackages = new ArrayList<>();

    /**
     * In OBSERVE mode, replay a GET request that ran N+1 queries with the fix switched on, and report what
     * the fix really does. For development and tests: the request runs a few more times.
     */
    private boolean prove = false;

    private final Dashboard dashboard = new Dashboard();

    /** The page at {@code /fetchwise/}. */
    public static class Dashboard {

        /** Serve the page. It names classes and endpoints, so turn it on only where you develop. */
        private boolean enabled = false;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }

    public enum Mode {
        /** Do nothing at all. */
        OFF,
        /** Record labels, never prefetch. */
        OBSERVE,
        /** Always prefetch {@code static-paths}: a hand-written plan. */
        STATIC,
        /** Smoothed use rate per (call site, path). */
        COUNTING,
        /** Smoothed use rate per (call site, path, endpoint). */
        COUNTING_ENDPOINT,
        /** Online logistic regression over hashed request features. */
        LEARNED
    }

    public Dashboard getDashboard() { return dashboard; }
    public boolean isProve() { return prove; }
    public void setProve(boolean prove) { this.prove = prove; }
    public Mode getMode() { return mode; }
    public void setMode(Mode mode) { this.mode = mode; }
    public double getExploration() { return exploration; }
    public void setExploration(double exploration) { this.exploration = exploration; }
    public int getMaxDepth() { return maxDepth; }
    public void setMaxDepth(int maxDepth) { this.maxDepth = maxDepth; }
    public int getMinObservations() { return minObservations; }
    public void setMinObservations(int minObservations) { this.minObservations = minObservations; }
    public double getPrior() { return prior; }
    public void setPrior(double prior) { this.prior = prior; }
    public double getConfidence() { return confidence; }
    public void setConfidence(double confidence) { this.confidence = confidence; }
    public double getWasteCost() { return wasteCost; }
    public void setWasteCost(double wasteCost) { this.wasteCost = wasteCost; }
    public int getLazyBatchSize() { return lazyBatchSize; }
    public void setLazyBatchSize(int lazyBatchSize) { this.lazyBatchSize = lazyBatchSize; }
    public List<String> getApplicationPackages() { return applicationPackages; }
    public void setApplicationPackages(List<String> applicationPackages) { this.applicationPackages = applicationPackages; }
    public long getSeed() { return seed; }
    public void setSeed(long seed) { this.seed = seed; }
    public List<String> getStaticPaths() { return staticPaths; }
    public void setStaticPaths(List<String> staticPaths) { this.staticPaths = staticPaths; }
}
