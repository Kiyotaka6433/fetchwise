package io.fetchwise.predict;

import io.fetchwise.context.CallContext;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Running mean of how many lazy loads a depth-2 path would have taken once its parent was loaded, per
 * (call site, path). A chain prefetch decides before the parent is loaded, so it has nothing to count
 * and uses this mean instead.
 */
public final class FanoutStats {

    private final Map<String, double[]> sums = new ConcurrentHashMap<>();

    public void record(CallContext context, String path, int loads) {
        double[] s = sums.computeIfAbsent(context.callSite() + "|" + path, k -> new double[2]);
        synchronized (s) {
            s[0] += loads;
            s[1]++;
        }
    }

    /** Mean loads seen, or -1 if this (call site, path) was never seen with its parent loaded. */
    public double mean(CallContext context, String path) {
        double[] s = sums.get(context.callSite() + "|" + path);
        if (s == null) {
            return -1;
        }
        synchronized (s) {
            return s[1] == 0 ? -1 : s[0] / s[1];
        }
    }
}
