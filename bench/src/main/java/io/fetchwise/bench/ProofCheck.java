package io.fetchwise.bench;

import io.fetchwise.FetchwiseReport;
import io.fetchwise.Proof;
import jakarta.persistence.EntityManagerFactory;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadPoolExecutor;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Checks fetchwise's proofs against the real thing. It lets fetchwise replay requests of an app, then starts
 * the app again without fetchwise, once unchanged and once with the batch size really set, sends the same
 * requests and compares the statements that Hibernate's own statistics count.
 *
 * <pre>java -cp ... io.fetchwise.bench.ProofCheck conduit|petclinic [requests]</pre>
 */
public final class ProofCheck {

    private static final String BATCH = "spring.jpa.properties.hibernate.default_batch_fetch_size=16";

    private interface Work {
        void with(ConfigurableApplicationContext ctx, Client client, List<Request> requests) throws Exception;
    }

    public static void main(String[] args) throws Exception {
        App app = Bench.APPS.get(args[0]);
        int count = args.length > 1 ? Integer.parseInt(args[1]) : 200;
        Map<Proof, Request> proofs = new LinkedHashMap<>();
        run(app, count, List.of("fetchwise.mode=OBSERVE", "fetchwise.prove=true"), (ctx, client, requests) -> {
            FetchwiseReport report = ctx.getBean(FetchwiseReport.class);
            ThreadPoolExecutor replays = ctx.getBean("fetchwiseReplays", ThreadPoolExecutor.class);
            Set<List<Object>> seen = new HashSet<>(); // what a proof measured; its verdicts can change later
            for (Request r : requests) {
                client.send(r);
                Thread.sleep(15); // the server hands the request over just after it has answered
                while (replays.getActiveCount() > 0 || !replays.getQueue().isEmpty()) {
                    Thread.sleep(5);
                }
                for (Proof p : report.proofs()) {
                    List<Object> runs = new ArrayList<>(List.of(p.endpoint(), String.valueOf(p.asItIs())));
                    p.attempts().stream().map(a -> a.changes() + " " + a.run()).sorted().forEach(runs::add);
                    if (seen.add(runs)) {
                        proofs.put(p, r);
                    }
                }
            }
            System.out.println(report);
        });
        Map<Proof, Long> unchanged = new IdentityHashMap<>();
        Map<Proof, Long> batched = new IdentityHashMap<>();
        run(app, 0, List.of("fetchwise.enabled=false"), (ctx, client, none) -> count(ctx, client, proofs, unchanged));
        run(app, 0, List.of("fetchwise.enabled=false", BATCH), (ctx, client, none) -> count(ctx, client, proofs, batched));

        System.out.printf("%n%-34s %22s %26s%n", "statements, " + app.name(), "unchanged", "batch size 16");
        System.out.printf("%-34s %11s %10s %15s %10s%n", "", "replayed", "real", "replayed", "real");
        int right = 0;
        int all = 0;
        for (Proof p : proofs.keySet()) {
            Integer predicted = p.attempts().stream()
                    .filter(a -> a.changes().size() == 1 && a.changes().get(0).contains("batch_fetch") && a.run() != null)
                    .map(a -> a.run().statements()).findFirst().orElse(null);
            if (p.asItIs() == null) {
                continue;
            }
            System.out.printf("%-34s %11d %10d %15s %10d%n", p.endpoint(), p.asItIs().statements(), unchanged.get(p),
                    predicted == null ? "-" : predicted, batched.get(p));
            all++;
            right += p.asItIs().statements() == unchanged.get(p) ? 1 : 0;
            if (predicted != null) {
                all++;
                right += predicted.longValue() == batched.get(p) ? 1 : 0;
            }
        }
        System.out.printf("%d of %d replayed counts are what the real application runs%n", right, all);
    }

    private static void count(ConfigurableApplicationContext ctx, Client client, Map<Proof, Request> proofs,
                              Map<Proof, Long> counts) {
        Statistics stats = ctx.getBean(EntityManagerFactory.class).unwrap(SessionFactory.class).getStatistics();
        proofs.forEach((proof, request) -> {
            long before = stats.getPrepareStatementCount();
            client.send(request);
            counts.put(proof, stats.getPrepareStatementCount() - before);
        });
    }

    private static int databases;

    private static void run(App app, int count, List<String> properties, Work work) throws Exception {
        List<String> args = new ArrayList<>(List.of("--server.port=0", "--spring.main.banner-mode=off",
                "--logging.level.root=ERROR", "--spring.jpa.properties.hibernate.generate_statistics=true",
                "--spring.datasource.url=" + app.h2Url("proof_" + app.name() + databases++)));
        args.addAll(app.appArgs());
        properties.forEach(p -> args.add("--" + p));
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(app.application())
                .run(args.toArray(String[]::new))) {
            Client client = new Client(Integer.parseInt(ctx.getEnvironment().getProperty("local.server.port")));
            // Reading requests only: the three runs have to see the same data.
            List<Request> requests = app.prepare(ctx, client, 7).next(count).stream()
                    .filter(r -> r.method().equals("GET")).toList();
            work.with(ctx, client, requests);
        }
    }
}
