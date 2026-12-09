package io.fetchwise.bench;

import io.fetchwise.bench.Bench.Policy;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.samples.petclinic.PetClinicApplication;

/** Spring PetClinic: server-rendered pages over owners, pets, visits and vets. */
final class PetClinic implements App {

    private static final String LEARNER = "fetchwise.seed=42";
    private static final String BATCH = "spring.jpa.properties.hibernate.default_batch_fetch_size=16";
    private static final String EAGER = "spring.jpa.mapping-resources=META-INF/petclinic-orm-eager.xml";

    @Override
    public String name() {
        return "petclinic";
    }

    @Override
    public Class<?> application() {
        return PetClinicApplication.class;
    }

    /** Its config is renamed from application.properties so it can share a classpath with Conduit. */
    @Override
    public List<String> appArgs() {
        // Conduit puts Spring Security on the shared classpath; PetClinic has no security of its own.
        return List.of("--spring.config.name=petclinic", "--spring.autoconfigure.exclude="
                + "org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration,"
                + "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration,"
                + "org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration,"
                + "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration");
    }

    @Override
    public List<Policy> policies() {
        return List.of(
                new Policy("EAGER", "upstream EAGER mappings (orm-eager.xml), no batching, no fetchwise",
                        List.of("fetchwise.enabled=false", EAGER)),
                new Policy("SHIPPED", "upstream as shipped: EAGER mappings + default_batch_fetch_size=16",
                        List.of("fetchwise.enabled=false", EAGER, BATCH)),
                new Policy("LAZY", "every association LAZY, no fetchwise",
                        List.of("fetchwise.enabled=false")),
                new Policy("BATCH16", "LAZY + hibernate.default_batch_fetch_size=16, no fetchwise",
                        List.of("fetchwise.enabled=false", BATCH)),
                new Policy("OBSERVE", "fetchwise labels every call but never prefetches (overhead only)",
                        List.of("fetchwise.mode=OBSERVE", LEARNER)),
                new Policy("STATIC", "fetchwise prefetches the upstream EAGER paths on every result",
                        List.of("fetchwise.mode=STATIC", "fetchwise.static-paths="
                                + "Owner.pets,Owner.pets.visits,Owner.pets.type,Pet.visits,Pet.type,Vet.specialties")),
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
                "--database=postgres",
                "--spring.sql.init.mode=always");
    }

    @Override
    public String h2Url(String database) {
        return "jdbc:h2:mem:" + database + ";DB_CLOSE_DELAY=-1";
    }

    @Override
    public RequestSource prepare(ConfigurableApplicationContext ctx, Client client, long seed) throws Exception {
        PetClinicWorld world = new PetClinicWorld(seed);
        world.insert(ctx.getBean(DataSource.class));
        return new PetClinicWorkload(world, seed + 1)::next;
    }

    @Override
    public List<String> groups() {
        return Arrays.stream(PetClinicWorkload.Group.values()).map(g -> g.label).toList();
    }

    @Override
    public String describe(long seed) {
        return String.format("PetClinic, %d generated owners with 1-%d pets each and 0-%d visits per pet, on top "
                + "of the app's own data.sql, seed %d.", PetClinicWorld.OWNERS, PetClinicWorld.MAX_PETS,
                PetClinicWorld.MAX_VISITS, seed);
    }
}
