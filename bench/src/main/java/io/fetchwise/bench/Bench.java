package io.fetchwise.bench;

import io.fetchwise.FetchwiseMetrics;
import jakarta.persistence.EntityManagerFactory;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Runs an app once per fetch policy against the same data and the same request sequence, and
 * writes what each policy cost. Requests go one at a time over real HTTP, so Hibernate's statement
 * counter can be read as an exact per-request delta, and open-in-view and the session-end labelling
 * run as they would in production.
 *
 * <pre>
 * --app NAME          conduit (default) or petclinic
 * --db h2|postgres     database (default h2); postgres needs --pg-url, --pg-user, --pg-password
 * --policies A,B,...   subset of the app's policies (default all)
 * --warmup N           requests before measuring (default 3000); the learners train here
 * --measure N          measured requests (default 3000)
 * --window N           learning-curve window (default 100)
 * --seed N             data and workload seed (default 7)
 * --out DIR            results directory (default bench/results)
 * --set "k=v;k2=v2"    extra app properties for every policy
 * </pre>
 */
public final class Bench {

    record Policy(String name, String description, List<String> properties) {
    }

    static final Map<String, App> APPS = Map.of("conduit", new Conduit(), "petclinic", new PetClinic());

    /** One request's cost. */
    record Sample(int index, String phase, String group, String path, boolean signedIn, int status,
                  long statements, long loads, long nanos, long overheadNanos, String digest) {
    }

    record Run(Policy policy, List<Sample> warmup, List<Sample> measure, FetchwiseMetrics.Snapshot warmupMetrics,
               FetchwiseMetrics.Snapshot measureMetrics) {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = parse(args);
        App app = APPS.get(options.getOrDefault("app", "conduit"));
        if (app == null) {
            throw new IllegalArgumentException("--app must be one of " + APPS.keySet());
        }
        String db = options.getOrDefault("db", "h2");
        int warmup = Integer.parseInt(options.getOrDefault("warmup", "3000"));
        int measure = Integer.parseInt(options.getOrDefault("measure", "3000"));
        int window = Integer.parseInt(options.getOrDefault("window", "100"));
        long seed = Long.parseLong(options.getOrDefault("seed", "7"));
        Path out = Path.of(options.getOrDefault("out", "bench/results"));
        List<String> wanted = options.containsKey("policies")
                ? List.of(options.get("policies").split(","))
                : app.policies().stream().map(Policy::name).toList();

        Map<String, Policy> byName = new LinkedHashMap<>();
        app.policies().forEach(p -> byName.put(p.name(), p));
        // Every policy runs in this one JVM, so later policies inherit a warmer JIT. --prime runs one
        // policy first and throws its numbers away, so the first measured policy isn't the cold one.
        if (options.containsKey("prime")) {
            Policy prime = policy(byName, options.get("prime"));
            System.out.printf("%n== %s %s (%s): priming the JVM, results discarded%n", app.name(), prime.name(), db);
            run(app, prime, db, options, seed, warmup, measure);
        }
        List<Run> runs = new ArrayList<>();
        for (String name : wanted) {
            Policy policy = policy(byName, name);
            System.out.printf("%n== %s %s (%s): %s%n", app.name(), policy.name(), db, policy.description());
            runs.add(run(app, policy, db, options, seed, warmup, measure));
        }
        Report report = new Report(app, db, warmup, measure, window, seed, runs);
        report.write(out);
        System.out.println("\nwrote " + report.directory(out).toAbsolutePath());
    }

    /**
     * Analyzes the seeded tables once and turns autovacuum off for them. Otherwise Postgres
     * re-analyzes partway through a run, on its own timer, and queries without a full ORDER BY can
     * switch plans and return rows in a different order: slow policies saw that switch and fast ones
     * finished before it, so both the response check and the latencies depended on run speed.
     */
    private static void freezeStatistics(javax.sql.DataSource dataSource) throws java.sql.SQLException {
        try (java.sql.Connection c = dataSource.getConnection(); java.sql.Statement st = c.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (java.sql.ResultSet rs = st.executeQuery(
                    "select tablename from pg_tables where schemaname = current_schema()")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            for (String table : tables) {
                st.execute("alter table \"" + table + "\" set (autovacuum_enabled = false)");
            }
            st.execute("analyze");
        }
    }

    private static Policy policy(Map<String, Policy> byName, String name) {
        Policy policy = byName.get(name.trim());
        if (policy == null) {
            throw new IllegalArgumentException("unknown policy " + name + "; one of " + byName.keySet());
        }
        return policy;
    }

    private static Run run(App app, Policy policy, String db, Map<String, String> options, long seed, int warmup,
                           int measure) throws Exception {
        List<String> args = new ArrayList<>(List.of(
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--logging.level.root=WARN",
                "--logging.level.sql=WARN",
                "--spring.jpa.properties.hibernate.generate_statistics=true"));
        args.addAll(app.appArgs());
        dumpPolicy = app.name() + "-" + db + "-" + policy.name();
        String database = "bench_" + app.name() + "_" + policy.name().toLowerCase();
        if (db.equals("postgres")) {
            String url = options.getOrDefault("pg-url", "jdbc:postgresql://localhost:55432/");
            String user = options.getOrDefault("pg-user", "postgres");
            String password = options.getOrDefault("pg-password", "bench");
            try (Connection c = DriverManager.getConnection(url + "postgres", user, password);
                 Statement s = c.createStatement()) {
                s.execute("drop database if exists " + database + " with (force)");
                s.execute("create database " + database);
            }
            args.addAll(app.databaseArgs(db, url + database, user, password));
        } else {
            args.add("--spring.datasource.url=" + app.h2Url(database));
        }
        for (String p : policy.properties()) {
            args.add("--" + p);
        }
        // --set "k=v;k2=v2" passes extra app properties to every policy, e.g. debug logging.
        if (options.containsKey("set")) {
            for (String p : options.get("set").split(";")) {
                args.add("--" + p);
            }
        }

        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(app.application())
                .run(args.toArray(String[]::new))) {
            int port = Integer.parseInt(ctx.getEnvironment().getProperty("local.server.port"));
            Statistics stats = ctx.getBean(EntityManagerFactory.class).unwrap(SessionFactory.class).getStatistics();
            FetchwiseMetrics metrics = ctx.getBeanProvider(FetchwiseMetrics.class).getIfAvailable(FetchwiseMetrics::new);
            Client client = new Client(port);

            App.RequestSource source = app.prepare(ctx, client, seed);
            if (db.equals("postgres")) {
                freezeStatistics(ctx.getBean(javax.sql.DataSource.class));
            }
            List<Request> warm = source.next(warmup);
            List<Request> measured = source.next(measure);

            FetchwiseMetrics.Snapshot m0 = metrics.snapshot();
            List<Sample> warmSamples = play("warmup", warm, client, stats, metrics, false);
            long failed = warmSamples.stream().filter(s -> s.status() >= 400).count();
            if (failed * 20 > warmSamples.size()) {
                Sample first = warmSamples.stream().filter(s -> s.status() >= 400).findFirst().orElseThrow();
                throw new IllegalStateException(failed + " of " + warmSamples.size() + " warm-up requests failed, e.g. "
                        + first.status() + " for " + first.path());
            }
            FetchwiseMetrics.Snapshot m1 = metrics.snapshot();
            List<Sample> measureSamples = play("measure", measured, client, stats, metrics, true);
            FetchwiseMetrics.Snapshot m2 = metrics.snapshot();
            Run run = new Run(policy, warmSamples, measureSamples, m1.minus(m0), m2.minus(m1));
            System.out.printf("   measured: %.2f statements/request, %d errors from fetchwise%n",
                    measureSamples.stream().mapToLong(Sample::statements).average().orElse(0),
                    run.measureMetrics().errors() + run.warmupMetrics().errors());
            return run;
        }
    }

    private static List<Sample> play(String phase, List<Request> requests, Client client,
                                     Statistics stats, FetchwiseMetrics metrics, boolean digest) {
        List<Sample> samples = new ArrayList<>(requests.size());
        for (int i = 0; i < requests.size(); i++) {
            Request r = requests.get(i);
            long s0 = stats.getPrepareStatementCount();
            long l0 = stats.getEntityLoadCount() + stats.getCollectionLoadCount();
            long o0 = metrics.snapshot().overheadNanos();
            Client.Response response = client.send(r);
            long s1 = stats.getPrepareStatementCount();
            long l1 = stats.getEntityLoadCount() + stats.getCollectionLoadCount();
            if (digest && DUMP != null) {
                dump(phase, i, response.body());
            }
            samples.add(new Sample(i, phase, r.group(), r.path(), r.token() != null, response.status(), s1 - s0,
                    l1 - l0, response.nanos(), metrics.snapshot().overheadNanos() - o0, digest ? Canonical.digest(response.body()) : ""));
        }
        return samples;
    }

    /** Set BENCH_DUMP to a directory to keep every measured response body, for finding a mismatch. */
    private static final String DUMP = System.getenv("BENCH_DUMP");
    private static String dumpPolicy = "";

    private static void dump(String phase, int index, String body) {
        try {
            java.nio.file.Path dir = java.nio.file.Path.of(DUMP, dumpPolicy);
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Files.writeString(dir.resolve(phase + "-" + index + ".txt"), body);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static Map<String, String> parse(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--") && i + 1 < args.length) {
                options.put(args[i].substring(2), args[++i]);
            }
        }
        return options;
    }
}
