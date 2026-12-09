package io.fetchwise.bench;

import io.fetchwise.bench.Bench.Policy;
import io.github.raeperd.realworld.RealWorldApplication;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.context.ConfigurableApplicationContext;

/** The RealWorld "Conduit" backend: a JSON API over articles, comments, favourites and follows. */
final class Conduit implements App {

    private static final String LEARNER = "fetchwise.seed=42";
    private static final String BATCH = "spring.jpa.properties.hibernate.default_batch_fetch_size=16";

    @Override
    public String name() {
        return "conduit";
    }

    @Override
    public Class<?> application() {
        return RealWorldApplication.class;
    }

    @Override
    public List<Policy> policies() {
        return List.of(
                new Policy("EAGER", "upstream mappings as shipped (orm-eager.xml), no fetchwise",
                        List.of("fetchwise.enabled=false", "spring.jpa.mapping-resources=META-INF/orm-eager.xml")),
                new Policy("LAZY", "every association LAZY, no fetchwise",
                        List.of("fetchwise.enabled=false")),
                new Policy("BATCH16", "LAZY + hibernate.default_batch_fetch_size=16, no fetchwise",
                        List.of("fetchwise.enabled=false", BATCH)),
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
                new Policy("COUNTING_BATCH16", "COUNTING on top of default_batch_fetch_size=16",
                        List.of("fetchwise.mode=COUNTING", LEARNER, BATCH)),
                new Policy("COUNTING_ENDPOINT_BATCH16", "COUNTING_ENDPOINT on top of default_batch_fetch_size=16",
                        List.of("fetchwise.mode=COUNTING_ENDPOINT", LEARNER, BATCH)),
                new Policy("LEARNED_BATCH16", "LEARNED on top of default_batch_fetch_size=16",
                        List.of("fetchwise.mode=LEARNED", LEARNER, BATCH)));
    }

    @Override
    public List<String> databaseArgs(String db, String jdbcUrl, String user, String password) {
        return List.of("--spring.datasource.url=" + jdbcUrl,
                "--spring.datasource.username=" + user,
                "--spring.datasource.password=" + password,
                "--spring.datasource.driver-class-name=org.postgresql.Driver",
                "--spring.sql.init.mode=always");
    }

    @Override
    public String h2Url(String database) {
        return "jdbc:h2:mem:" + database + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE";
    }

    @Override
    public RequestSource prepare(ConfigurableApplicationContext ctx, Client client, long seed) throws Exception {
        ConduitWorld world = new ConduitWorld(seed);
        world.signUp(client);
        world.insert(ctx.getBean(DataSource.class));
        return new ConduitWorkload(world, seed + 1)::next;
    }

    @Override
    public List<String> groups() {
        return Arrays.stream(ConduitWorkload.Group.values()).map(g -> g.label).toList();
    }

    @Override
    public String describe(long seed) {
        return String.format("Conduit, %d users, %d articles, seed %d.", ConduitWorld.USERS,
                ConduitWorld.USERS * ConduitWorld.ARTICLES_PER_USER, seed);
    }
}
