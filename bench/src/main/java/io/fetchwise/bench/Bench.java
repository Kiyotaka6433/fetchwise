package io.fetchwise.bench;

import io.fetchwise.FetchwiseMetrics;
import io.github.raeperd.realworld.RealWorldApplication;
import jakarta.persistence.EntityManagerFactory;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Runs Conduit once per fetch policy against the same data and the same request sequence, and
 * writes what each policy cost. Requests go one at a time over real HTTP, so Hibernate's statement
 * counter can be read as an exact per-request delta, and open-in-view and the session-end labelling
 * run as they would in production.
 *
 * <pre>
 * --db h2|postgres     database (default h2); postgres needs --pg-url, --pg-user, --pg-password
 * --policies A,B,...   subset of {@link #POLICIES} (default all)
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

    private static final String LEARNER = "fetchwise.seed=42";

    static final List<Policy> POLICIES = List.of(
            new Policy("EAGER", "upstream mappings as shipped (orm-eager.xml), no fetchwise",
                    List.of("fetchwise.enabled=false", "spring.jpa.mapping-resources=META-INF/orm-eager.xml")),
            new Policy("LAZY", "every association LAZY, no fetchwise",
                    List.of("fetchwise.enabled=false")),
            new Policy("BATCH16", "LAZY + hibernate.default_batch_fetch_size=16, no fetchwise",
                    List.of("fetchwise.enabled=false", "spring.jpa.properties.hibernate.default_batch_fetch_size=16")),
            new Policy("OBSERVE", "fetchwise labels every call but never prefetches (overhead only)",
                    List.of("fetchwise.mode=OBSERVE", LEARNER)),
            new Policy("STATIC", "fetchwise prefetches the upstream EAGER paths on every Article result",
                    List.of("fetchwise.mode=STATIC",
                            "fetchwise.static-paths=Article.author,Article.userFavorited,Article.contents.tags")),
            new Policy("COUNTING", "fetchwise, use rate per (call site, path)",
                    List.of("fetchwise.mode=COUNTING", LEARNER)),
            new Policy("COUNTING_ENDPOINT", "fetchwise, use rate per (call site, path, endpoint)",
                    List.of("fetchwise.mode=COUNTING_ENDPOINT", LEARNER)),
            new Policy("LEARNED", "fetchwise, online logistic regression over request features",
                    List.of("fetchwise.mode=LEARNED", LEARNER)),
            new Policy("LEARNED_BATCH16", "LEARNED on top of default_batch_fetch_size=16",
                    List.of("fetchwise.mode=LEARNED", LEARNER,
                            "spring.jpa.properties.hibernate.default_batch_fetch_size=16")));

    /** One request's cost. */
    record Sample(int index, String phase, String group, String path, boolean signedIn, int status,
                  long statements, long loads, long nanos, long overheadNanos, String digest) {
    }

    record Run(Policy policy, List<Sample> warmup, List<Sample> measure, FetchwiseMetrics.Snapshot warmupMetrics,
               FetchwiseMetrics.Snapshot measureMetrics) {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = parse(args);
        String db = options.getOrDefault("db", "h2");
        int warmup = Integer.parseInt(options.getOrDefault("warmup", "3000"));
        int measure = Integer.parseInt(options.getOrDefault("measure", "3000"));
        int window = Integer.parseInt(options.getOrDefault("window", "100"));
        long seed = Long.parseLong(options.getOrDefault("seed", "7"));
        Path out = Path.of(options.getOrDefault("out", "bench/results"));
        List<String> wanted = options.containsKey("policies")
                ? List.of(options.get("policies").split(","))
                : POLICIES.stream().map(Policy::name).toList();

        List<Run> runs = new ArrayList<>();
        for (Policy policy : POLICIES) {
            if (!wanted.contains(policy.name())) {
                continue;
            }
            System.out.printf("%n== %s (%s): %s%n", policy.name(), db, policy.description());
            runs.add(run(policy, db, options, seed, warmup, measure));
        }
        new Report(db, warmup, measure, window, seed, runs).write(out);
        System.out.println("\nwrote " + out.resolve(db).toAbsolutePath());
    }

    private static Run run(Policy policy, String db, Map<String, String> options, long seed, int warmup,
                           int measure) throws Exception {
        List<String> args = new ArrayList<>(List.of(
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--logging.level.root=WARN",
                "--logging.level.sql=WARN",
                "--spring.jpa.properties.hibernate.generate_statistics=true"));
        String database = "bench_" + policy.name().toLowerCase();
        if (db.equals("postgres")) {
            String url = options.getOrDefault("pg-url", "jdbc:postgresql://localhost:55432/");
            String user = options.getOrDefault("pg-user", "postgres");
            String password = options.getOrDefault("pg-password", "bench");
            try (Connection c = DriverManager.getConnection(url + "postgres", user, password);
                 Statement s = c.createStatement()) {
                s.execute("drop database if exists " + database + " with (force)");
                s.execute("create database " + database);
            }
            args.addAll(List.of("--spring.datasource.url=" + url + database,
                    "--spring.datasource.username=" + user,
                    "--spring.datasource.password=" + password,
                    "--spring.datasource.driver-class-name=org.postgresql.Driver",
                    "--spring.sql.init.mode=always"));
        } else {
            args.add("--spring.datasource.url=jdbc:h2:mem:" + database
                    + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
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

        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(RealWorldApplication.class)
                .run(args.toArray(String[]::new))) {
            int port = Integer.parseInt(ctx.getEnvironment().getProperty("local.server.port"));
            Statistics stats = ctx.getBean(EntityManagerFactory.class).unwrap(SessionFactory.class).getStatistics();
            FetchwiseMetrics metrics = ctx.getBeanProvider(FetchwiseMetrics.class).getIfAvailable(FetchwiseMetrics::new);
            Client client = new Client(port);

            World world = new World(seed);
            world.signUp(client);
            world.insert(ctx.getBean(DataSource.class));
            Workload workload = new Workload(world, seed + 1);
            List<Workload.Request> warm = workload.next(warmup);
            List<Workload.Request> measured = workload.next(measure);

            FetchwiseMetrics.Snapshot m0 = metrics.snapshot();
            List<Sample> warmSamples = play("warmup", warm, client, stats, metrics, false);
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

    private static List<Sample> play(String phase, List<Workload.Request> requests, Client client,
                                     Statistics stats, FetchwiseMetrics metrics, boolean digest) {
        List<Sample> samples = new ArrayList<>(requests.size());
        for (int i = 0; i < requests.size(); i++) {
            Workload.Request r = requests.get(i);
            long s0 = stats.getPrepareStatementCount();
            long l0 = stats.getEntityLoadCount() + stats.getCollectionLoadCount();
            long o0 = metrics.snapshot().overheadNanos();
            Client.Response response = client.send(r.method(), r.path(), r.body(), r.token());
            long s1 = stats.getPrepareStatementCount();
            long l1 = stats.getEntityLoadCount() + stats.getCollectionLoadCount();
            samples.add(new Sample(i, phase, r.group(), r.path(), r.token() != null, response.status(), s1 - s0,
                    l1 - l0, response.nanos(), metrics.snapshot().overheadNanos() - o0, digest ? Canonical.digest(response.body()) : ""));
        }
        return samples;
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
