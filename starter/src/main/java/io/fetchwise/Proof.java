package io.fetchwise;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * What happened when one request was replayed as it is and again with each fix switched on.
 *
 * @param asItIs         the request without any change
 * <p>It is about the requests that were replayed, not about every request that this endpoint may get.
 *
 * @param attempts       the fixes that were tried, the best first and the rejected last
 * @param best           the attempt with the fewest queries that was not rejected, or null
 * @param notTried       findings of this request whose fix can't be switched on from outside
 * @param alsoAffects    other callers of a changed method that would load the association without reading it
 * @param responseVaries the response differs from one call to the next even without a change, so it was not compared
 * @param problem        why nothing was proven, or null
 */
public record Proof(String endpoint, Run asItIs, List<Attempt> attempts, Attempt best, List<String> notTried,
                    List<String> alsoAffects, boolean responseVaries, String problem) {

    /** Fixes first; of those the fewest queries, then the fewest changes, then the fewest entities. */
    static final Comparator<Attempt> BEST_FIRST = Comparator.comparing((Attempt a) -> a.rejected() != null)
            .thenComparingInt(a -> a.run() == null ? Integer.MAX_VALUE : a.run().statements())
            .thenComparingInt(a -> a.changes().size())
            .thenComparingInt(a -> a.run() == null ? Integer.MAX_VALUE : a.run().entities());

    /**
     * What one replay did.
     *
     * @param statements the statements Hibernate ran
     * @param entities   the entities it loaded
     */
    public record Run(int statements, int entities) {
    }

    /**
     * @param run      null if the request failed
     * @param rejected why this is no fix, or null
     */
    public record Attempt(List<String> changes, Run run, String rejected) {
    }

    @Override
    public String toString() {
        String line = System.lineSeparator();
        StringBuilder out = new StringBuilder(endpoint);
        if (asItIs != null) {
            out.append(", replayed: ").append(queries(asItIs.statements())).append(" as it is");
        }
        for (Attempt a : attempts) {
            out.append(line).append("    ").append(a == best ? "best  " : a.rejected() != null ? "no    " : "      ");
            if (a.run() != null) {
                out.append(String.format(Locale.ROOT, "%-12s ", queries(a.run().statements())));
            }
            out.append(String.join(" and ", a.changes()));
            if (a.rejected() != null) {
                out.append(" (").append(a.rejected()).append(')');
            } else if (!responseVaries) {
                out.append(" (same response)");
            }
        }
        if (problem != null) {
            out.append(line).append("    nothing proven: ").append(problem);
        }
        if (responseVaries) {
            out.append(line).append("    The response differs from one call to the next, so it was not compared.");
        }
        notTried.forEach(n -> out.append(line).append("    not tried: ").append(n));
        alsoAffects.forEach(a -> out.append(line).append("    careful: ").append(a));
        return out.toString();
    }

    private static String queries(int n) {
        return n + (n == 1 ? " query" : " queries");
    }
}
