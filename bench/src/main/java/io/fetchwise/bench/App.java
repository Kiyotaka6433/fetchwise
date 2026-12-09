package io.fetchwise.bench;

import java.util.List;
import org.springframework.context.ConfigurableApplicationContext;

/** A benchmark app: how to start it, the policies to compare, its data and its request mix. */
interface App {

    /** Short name used on the command line and in result paths. */
    String name();

    /** The app's {@code @SpringBootApplication} class. */
    Class<?> application();

    List<Bench.Policy> policies();

    /** Arguments every run of this app gets, e.g. its config file name. */
    default List<String> appArgs() {
        return List.of();
    }

    /** App arguments that point it at a fresh database; {@code db} is h2 or postgres. */
    List<String> databaseArgs(String db, String jdbcUrl, String user, String password);

    /** The H2 URL for one policy's in-memory database. */
    String h2Url(String database);

    /** Builds the data set in the running app and returns the request sequence for this seed. */
    RequestSource prepare(ConfigurableApplicationContext ctx, Client client, long seed) throws Exception;

    /** Endpoint groups, in report order. */
    List<String> groups();

    /** One paragraph on the data and the mix, for the summary. */
    String describe(long seed);

    /** An endless, seeded request sequence. */
    interface RequestSource {
        List<Request> next(int n);
    }
}
