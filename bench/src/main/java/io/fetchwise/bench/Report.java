package io.fetchwise.bench;

import io.fetchwise.FetchwiseMetrics;
import io.fetchwise.bench.Bench.Run;
import io.fetchwise.bench.Bench.Sample;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.ToLongFunction;

/** Writes the summary (markdown), the tables behind it (CSV) and every request (raw CSV). */
final class Report {

    private final App app;
    private final String db;
    private final int warmup;
    private final int measure;
    private final int window;
    private final long seed;
    private final List<Run> runs;
    private final Optional<Run> lazy;

    Report(App app, String db, int warmup, int measure, int window, long seed, List<Run> runs) {
        this.app = app;
        this.db = db;
        this.warmup = warmup;
        this.measure = measure;
        this.window = window;
        this.seed = seed;
        this.runs = runs;
        this.lazy = runs.stream().filter(r -> r.policy().name().equals("LAZY")).findFirst();
    }

    Path directory(Path out) {
        return out.resolve(app.name()).resolve(db);
    }

    void write(Path out) throws IOException {
        Path dir = directory(out);
        Path raw = out.resolve("raw");
        Files.createDirectories(dir);
        Files.createDirectories(raw);
        for (Run run : runs) {
            StringBuilder csv = new StringBuilder("phase,index,group,signed_in,status,statements,loads,micros,overhead_micros,digest,path\n");
            for (List<Sample> phase : List.of(run.warmup(), run.measure())) {
                for (Sample s : phase) {
                    csv.append(s.phase()).append(',').append(s.index()).append(',').append(s.group()).append(',')
                            .append(s.signedIn()).append(',').append(s.status()).append(',').append(s.statements())
                            .append(',').append(s.loads()).append(',').append(s.nanos() / 1000).append(',')
                            .append(s.overheadNanos() / 1000).append(',')
                            .append(s.digest()).append(',').append(s.path()).append('\n');
                }
            }
            Files.writeString(raw.resolve(app.name() + "-" + db + "-" + run.policy().name() + ".csv"), csv);
        }
        Files.writeString(dir.resolve("policies.csv"), policiesCsv());
        Files.writeString(dir.resolve("groups.csv"), groupsCsv());
        Files.writeString(dir.resolve("learning.csv"), learningCsv());
        Files.writeString(dir.resolve("summary.md"), summary());
    }

    private String policiesCsv() {
        StringBuilder b = new StringBuilder("policy,statements_per_request,loads_per_request,p50_ms,p95_ms,p99_ms,"
                + "mismatches_vs_lazy,non_2xx,fetchwise_errors,tracked_calls,prefetched_paths,prefetch_statements,"
                + "explore_calls,labels,overhead_us_per_tracked_call\n");
        for (Run r : runs) {
            FetchwiseMetrics.Snapshot m = r.measureMetrics();
            b.append(String.format(Locale.ROOT, "%s,%.3f,%.3f,%.3f,%.3f,%.3f,%s,%d,%d,%d,%d,%d,%d,%d,%.2f%n",
                    r.policy().name(), mean(r.measure(), Sample::statements), mean(r.measure(), Sample::loads),
                    percentile(r.measure(), 50), percentile(r.measure(), 95), percentile(r.measure(), 99),
                    mismatches(r).map(String::valueOf).orElse(""), non2xx(r),
                    m.errors() + r.warmupMetrics().errors(), m.trackedCalls(), m.prefetchedPaths(),
                    m.prefetchStatements(), m.exploreCalls(), m.labels(), overheadMicros(m)));
        }
        return b.toString();
    }

    private String groupsCsv() {
        StringBuilder b = new StringBuilder("policy,group,requests,statements_per_request,loads_per_request,p50_ms\n");
        for (Run r : runs) {
            for (Map.Entry<String, List<Sample>> e : byGroup(r.measure()).entrySet()) {
                b.append(String.format(Locale.ROOT, "%s,%s,%d,%.3f,%.3f,%.3f%n", r.policy().name(), e.getKey(),
                        e.getValue().size(), mean(e.getValue(), Sample::statements),
                        mean(e.getValue(), Sample::loads), percentile(e.getValue(), 50)));
            }
        }
        return b.toString();
    }

    private String learningCsv() {
        StringBuilder b = new StringBuilder("policy,phase,window_start,statements_per_request\n");
        for (Run r : runs) {
            for (List<Sample> phase : List.of(r.warmup(), r.measure())) {
                for (int from = 0; from < phase.size(); from += window) {
                    List<Sample> w = phase.subList(from, Math.min(phase.size(), from + window));
                    b.append(String.format(Locale.ROOT, "%s,%s,%d,%.3f%n", r.policy().name(), w.getFirst().phase(),
                            from, mean(w, Sample::statements)));
                }
            }
        }
        return b.toString();
    }

    private String summary() {
        StringBuilder b = new StringBuilder();
        b.append("# Benchmark results: ").append(app.name()).append(", ").append(db).append("\n\n");
        b.append(app.describe(seed)).append(String.format(Locale.ROOT, " %d warm-up requests, then %d "
                        + "measured requests, sent one at a time over HTTP. Statement counts come from Hibernate's "
                        + "statistics, read before and after each request. Generated by "
                        + "`./gradlew :bench:run --args=\"--app %s --db %s\"`.%n%n",
                warmup, measure, app.name(), db));

        b.append("## Measured phase\n\n");
        b.append("| Policy | Statements / request | vs LAZY | Rows loaded / request | Extra rows vs LAZY "
                + "| p50 ms | p95 ms | Responses differing from LAZY |\n");
        b.append("|---|---:|---:|---:|---:|---:|---:|---:|\n");
        double lazyStatements = lazy.map(r -> mean(r.measure(), Sample::statements)).orElse(Double.NaN);
        double lazyLoads = lazy.map(r -> mean(r.measure(), Sample::loads)).orElse(Double.NaN);
        for (Run r : runs) {
            double s = mean(r.measure(), Sample::statements);
            double l = mean(r.measure(), Sample::loads);
            b.append(String.format(Locale.ROOT, "| %s | %.2f | %s | %.1f | %s | %.2f | %.2f | %s |%n",
                    r.policy().name(), s, pct(s, lazyStatements), l, signed(l - lazyLoads),
                    percentile(r.measure(), 50), percentile(r.measure(), 95),
                    mismatches(r).map(String::valueOf).orElse("n/a")));
        }

        b.append("\n## Statements per request by endpoint (measured phase)\n\n");
        Set<String> groups = new LinkedHashSet<>(app.groups());
        b.append("| Endpoint | n |");
        for (Run r : runs) {
            b.append(' ').append(r.policy().name()).append(" |");
        }
        b.append("\n|---|---:|");
        b.append("---:|".repeat(runs.size()));
        b.append('\n');
        for (String g : groups) {
            List<Sample> any = byGroup(runs.getFirst().measure()).getOrDefault(g, List.of());
            b.append("| `").append(g).append("` | ").append(any.size()).append(" |");
            for (Run r : runs) {
                List<Sample> samples = byGroup(r.measure()).getOrDefault(g, List.of());
                b.append(String.format(Locale.ROOT, " %.2f |", mean(samples, Sample::statements)));
            }
            b.append('\n');
        }

        b.append("\n## fetchwise internals (measured phase)\n\n");
        b.append("| Policy | Tracked calls | Explored | Paths prefetched | Prefetch statements | Labels "
                + "| Overhead µs / tracked call (mean) | Overhead µs / request (median, p95) | Errors |\n");
        b.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (Run r : runs) {
            FetchwiseMetrics.Snapshot m = r.measureMetrics();
            if (m.trackedCalls() == 0) {
                continue;
            }
            long[] overhead = r.measure().stream().mapToLong(Sample::overheadNanos).sorted().toArray();
            b.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d | %d | %.1f | %.0f, %.0f | %d |%n",
                    r.policy().name(), m.trackedCalls(), m.exploreCalls(), m.prefetchedPaths(),
                    m.prefetchStatements(), m.labels(), overheadMicros(m), at(overhead, 50) / 1000.0,
                    at(overhead, 95) / 1000.0, m.errors() + r.warmupMetrics().errors()));
        }

        b.append("\n## Learning curve (statements per request, windows of ").append(window).append(")\n\n");
        List<Run> learners = runs.stream()
                .filter(r -> r.policy().name().startsWith("COUNTING") || r.policy().name().startsWith("LEARNED")
                        || r.policy().name().equals("LAZY") || r.policy().name().equals("BATCH16"))
                .toList();
        b.append("| Requests seen |");
        for (Run r : learners) {
            b.append(' ').append(r.policy().name()).append(" |");
        }
        b.append("\n|---:|").append("---:|".repeat(learners.size())).append('\n');
        if (!learners.isEmpty()) {
            List<Sample> all0 = concat(learners.getFirst());
            List<Integer> starts = new ArrayList<>();
            for (int from = 0; from < all0.size(); from += window) {
                if (from < 10 * window || from % (5 * window) == 0) {
                    starts.add(from);
                }
            }
            for (int from : starts) {
                b.append("| ").append(from).append(" |");
                for (Run r : learners) {
                    List<Sample> all = concat(r);
                    List<Sample> w = all.subList(Math.min(from, all.size()), Math.min(all.size(), from + window));
                    b.append(String.format(Locale.ROOT, " %.2f |", mean(w, Sample::statements)));
                }
                b.append('\n');
            }
        }
        b.append("\nThe same request sequence feeds every column; rows past ").append(warmup)
                .append(" are the measured phase.\n");
        return b.toString();
    }

    private Optional<Long> mismatches(Run r) {
        if (lazy.isEmpty() || lazy.get() == r) {
            return lazy.isEmpty() ? Optional.empty() : Optional.of(0L);
        }
        List<Sample> base = lazy.get().measure();
        long n = 0;
        for (int i = 0; i < Math.min(base.size(), r.measure().size()); i++) {
            if (!base.get(i).digest().equals(r.measure().get(i).digest())
                    || base.get(i).status() != r.measure().get(i).status()) {
                n++;
            }
        }
        return Optional.of(n);
    }

    private static long non2xx(Run r) {
        return r.measure().stream().filter(s -> s.status() >= 400).count();
    }

    private static List<Sample> concat(Run r) {
        List<Sample> all = new ArrayList<>(r.warmup());
        all.addAll(r.measure());
        return all;
    }

    private static Map<String, List<Sample>> byGroup(List<Sample> samples) {
        Map<String, List<Sample>> out = new LinkedHashMap<>();
        for (Sample s : samples) {
            out.computeIfAbsent(s.group(), k -> new ArrayList<>()).add(s);
        }
        return out;
    }

    private static double mean(List<Sample> samples, ToLongFunction<Sample> f) {
        return samples.stream().mapToLong(f).average().orElse(Double.NaN);
    }

    private static double percentile(List<Sample> samples, int p) {
        if (samples.isEmpty()) {
            return Double.NaN;
        }
        long[] nanos = samples.stream().mapToLong(Sample::nanos).toArray();
        Arrays.sort(nanos);
        int i = (int) Math.ceil(p / 100.0 * nanos.length) - 1;
        return nanos[Math.max(0, i)] / 1e6;
    }

    private static long at(long[] sorted, int p) {
        return sorted.length == 0 ? 0 : sorted[Math.max(0, (int) Math.ceil(p / 100.0 * sorted.length) - 1)];
    }

    private static double overheadMicros(FetchwiseMetrics.Snapshot m) {
        return m.trackedCalls() == 0 ? 0 : m.overheadNanos() / 1000.0 / m.trackedCalls();
    }

    private static String pct(double value, double base) {
        if (Double.isNaN(base) || base == 0) {
            return "";
        }
        return String.format(Locale.ROOT, "%+.0f%%", 100 * (value - base) / base);
    }

    private static String signed(double v) {
        return Double.isNaN(v) ? "" : String.format(Locale.ROOT, "%+.1f", v);
    }
}
