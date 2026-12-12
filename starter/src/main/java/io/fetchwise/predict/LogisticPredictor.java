package io.fetchwise.predict;

import io.fetchwise.context.CallContext;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Online logistic regression over hashed features, trained with per-coordinate AdaGrad and L2.
 *
 * <p>Every feature is crossed with the (call site, path) base key, and the base key alone acts as a
 * bias. With no other features this is close to {@link CountingPredictor}; anything it does better
 * comes from the request context. Feature hashing keeps memory fixed (2^bits floats twice).
 */
public final class LogisticPredictor implements Predictor {

    private final int mask;
    private final float[] weights;
    private final float[] squaredGradients;
    private final double learningRate;
    private final double l2;
    private final double priorLogit;
    private final Map<String, AtomicLong> observations = new ConcurrentHashMap<>();

    /** @param prior use rate assumed before any labels; the same prior {@link CountingPredictor} uses */
    public LogisticPredictor(double prior) {
        this(20, 0.5, 1e-4, prior);
    }

    public LogisticPredictor(int bits, double learningRate, double l2, double prior) {
        this.priorLogit = Math.log(prior / (1 - prior));
        this.mask = (1 << bits) - 1;
        this.weights = new float[1 << bits];
        this.squaredGradients = new float[1 << bits];
        this.learningRate = learningRate;
        this.l2 = l2;
    }

    @Override
    public double probability(CallContext context, String path) {
        return sigmoid(score(indices(context, path)));
    }

    @Override
    public long observations(CallContext context, String path) {
        AtomicLong n = observations.get(observationKey(context, path));
        return n == null ? 0 : n.get();
    }

    @Override
    public synchronized void update(CallContext context, String path, boolean used) {
        int[] x = indices(context, path);
        double gradient = sigmoid(score(x)) - (used ? 1 : 0);
        for (int i : x) {
            double g = gradient + l2 * weights[i];
            squaredGradients[i] += (float) (g * g);
            weights[i] -= (float) (learningRate * g / Math.sqrt(squaredGradients[i] + 1e-8));
        }
        String key = observationKey(context, path);
        // Capped like CountingPredictor's table: a key that doesn't fit has no labels and is never prefetched.
        if (observations.containsKey(key) || observations.size() < CountingPredictor.MAX_KEYS) {
            observations.computeIfAbsent(key, k -> new AtomicLong()).incrementAndGet();
        }
    }

    /**
     * Labels are counted per endpoint: the model can separate endpoints, so its confidence about one
     * endpoint should rest on that endpoint's labels, not on the call site's total.
     */
    private static String observationKey(CallContext context, String path) {
        return context.callSite() + "|" + path + "|" + context.endpoint();
    }

    private double score(int[] x) {
        double z = priorLogit;
        for (int i : x) {
            z += weights[i];
        }
        return z;
    }

    private int[] indices(CallContext context, String path) {
        String base = context.callSite() + "|" + path;
        int[] x = new int[context.features().size() + 1];
        x[0] = hash(base);
        for (int i = 0; i < context.features().size(); i++) {
            x[i + 1] = hash(base + "|" + context.features().get(i));
        }
        return x;
    }

    private int hash(String s) {
        // 64-bit FNV-1a folded to the table size; String.hashCode collides too easily on similar keys.
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x100000001b3L;
        }
        return (int) (h ^ (h >>> 32)) & mask;
    }

    private static double sigmoid(double z) {
        return 1 / (1 + Math.exp(-z));
    }
}
