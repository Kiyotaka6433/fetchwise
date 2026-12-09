package io.fetchwise.predict;

import io.fetchwise.context.CallContext;

/** Estimates how likely a call's results are to use an association path. */
public interface Predictor {

    /** Probability in [0, 1] that {@code path} gets used after this call. */
    double probability(CallContext context, String path);

    /** Labels seen so far for this (call site, path); prefetching waits for a few. */
    long observations(CallContext context, String path);

    /** One label from a call where {@code path} was left lazy. */
    void update(CallContext context, String path, boolean used);
}
