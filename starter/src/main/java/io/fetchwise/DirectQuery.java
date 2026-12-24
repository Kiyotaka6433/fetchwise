package io.fetchwise;

import java.lang.StackWalker.StackFrame;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A statement that the application caused without a repository, and how. */
enum DirectQuery {

    /** A query, or a find by id, on the EntityManager. */
    QUERY("EntityManager query on "),
    /** An association that was read later. */
    LAZY("Lazy loading of "),
    /** An EAGER association, loaded while the rows of the query were read. */
    EAGER("EAGER loading of ");

    private static final Pattern TABLE = Pattern.compile("\\bfrom\\s+([\\w.\"`]+)", Pattern.CASE_INSENSITIVE);

    private final String label;

    DirectQuery(String label) {
        this.label = label;
    }

    /** What the statement is, by the table it reads first. */
    String describe(String sql) {
        Matcher table = TABLE.matcher(sql);
        return label + (table.find() ? table.group(1) : "?");
    }

    String advice(boolean varied) {
        if (this != QUERY) {
            return "add join fetch to the query that loads these entities, or set"
                    + " spring.jpa.properties.hibernate.default_batch_fetch_size";
        }
        return varied ? "ask for all the values in one query, such as: where x in :values;"
                + " if the value is always the same, run it once"
                : "run it once and pass the result on";
    }

    /** Reads from the frames of Hibernate, innermost first, why a statement runs. The outermost cause decides. */
    static final class Reason {
        private DirectQuery kind;
        private boolean ignored;

        void look(StackFrame frame) {
            String type = frame.getClassName();
            if (!type.startsWith("org.hibernate.")) {
                return;
            }
            String method = frame.getMethodName();
            if (type.startsWith("org.hibernate.id.") || method.equals("merge") || method.equals("refresh")) {
                ignored = true; // part of a write
            } else if (type.equals("org.hibernate.collection.spi.AbstractPersistentCollection")
                    || type.equals("org.hibernate.proxy.AbstractLazyInitializer")
                    || type.startsWith("org.hibernate.bytecode.enhance.spi.interceptor.")) {
                kind = LAZY;
            } else if (kind == null && type.startsWith("org.hibernate.sql.results.graph.")) {
                kind = EAGER;
            } else if (type.startsWith("org.hibernate.query.")
                    || type.startsWith("org.hibernate.internal.") && (method.equals("find") || method.equals("get"))) {
                // An EAGER list is initialized like a lazy one, but by the query itself.
                kind = kind == null || kind == QUERY ? QUERY : EAGER;
            }
        }

        /** Null if this is not a loop anyone could fix. */
        DirectQuery kind() {
            return ignored ? null : kind;
        }
    }
}
