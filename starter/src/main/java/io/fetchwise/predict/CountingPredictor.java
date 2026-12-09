package io.fetchwise.predict;

import io.fetchwise.context.CallContext;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Beta-smoothed use rate per key: the AutoFetch idea. The key is (call site, path), or
 * (call site, path, endpoint) when {@code perEndpoint} is set.
 */
public final class CountingPredictor implements Predictor {

    private final boolean perEndpoint;
    private final double prior;
    private final Map<String, AtomicLongArray> counts = new ConcurrentHashMap<>();

    /**
     * @param prior use rate assumed before any labels, worth two observations. Most associations are
     *              not read by most calls, so a low prior keeps a few lazy calls from looking like a 50/50 coin.
     */
    public CountingPredictor(boolean perEndpoint, double prior) {
        this.perEndpoint = perEndpoint;
        this.prior = prior;
    }

    @Override
    public double probability(CallContext context, String path) {
        AtomicLongArray c = counts.get(key(context, path));
        long used = c == null ? 0 : c.get(0);
        long seen = c == null ? 0 : c.get(1);
        return (used + 2 * prior) / (seen + 2.0);
    }

    @Override
    public long observations(CallContext context, String path) {
        AtomicLongArray c = counts.get(key(context, path));
        return c == null ? 0 : c.get(1);
    }

    @Override
    public void update(CallContext context, String path, boolean used) {
        AtomicLongArray c = counts.computeIfAbsent(key(context, path), k -> new AtomicLongArray(2));
        if (used) {
            c.incrementAndGet(0);
        }
        c.incrementAndGet(1);
    }

    private String key(CallContext context, String path) {
        String base = context.callSite() + "|" + path;
        return perEndpoint ? base + "|" + context.endpoint() : base;
    }
}
