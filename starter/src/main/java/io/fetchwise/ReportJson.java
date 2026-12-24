package io.fetchwise;

import io.fetchwise.FetchwiseReport.Finding;
import io.fetchwise.FetchwiseReport.Seen;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The report as JSON for the page. Written by hand because Spring Boot 3 and 4 come with different major
 * versions of Jackson, and the application may have changed how its own names are written.
 */
final class ReportJson {

    private ReportJson() {
    }

    static String write(FetchwiseReport report, FetchwiseProperties.Mode mode, long startedAt,
                        String application) {
        return "{\"application\":" + quoted(application) + ",\"mode\":" + quoted(mode.name()) + ",\"startedAt\":" + startedAt
                + ",\"findings\":" + array(report.findings(), ReportJson::finding)
                + ",\"seen\":" + array(report.seen(), ReportJson::seen)
                + ",\"proofs\":" + array(report.proofs(), ReportJson::proof) + "}";
    }

    private static String proof(Proof p) {
        return "{\"endpoint\":" + quoted(p.endpoint())
                + ",\"queries\":" + (p.asItIs() == null ? "null" : p.asItIs().statements())
                + ",\"attempts\":" + array(p.attempts(), a -> "{\"changes\":" + array(a.changes(), ReportJson::quoted)
                        + ",\"queries\":" + (a.run() == null ? "null" : a.run().statements())
                        + ",\"best\":" + (a == p.best()) + ",\"rejected\":" + quoted(a.rejected()) + "}")
                + ",\"notTried\":" + array(p.notTried(), ReportJson::quoted)
                + ",\"careful\":" + array(p.alsoAffects(), ReportJson::quoted)
                + ",\"responseVaries\":" + p.responseVaries()
                + ",\"problem\":" + quoted(p.problem()) + "}";
    }

    private static <T> String array(List<T> items, Function<T, String> write) {
        return items.stream().map(write).collect(Collectors.joining(",", "[", "]"));
    }

    private static String finding(Finding f) {
        return "{\"kind\":" + quoted(f.kind().name())
                + ",\"repositoryMethod\":" + quoted(f.repositoryMethod())
                + ",\"calledFrom\":" + quoted(f.calledFrom())
                + ",\"endpoint\":" + quoted(f.endpoint())
                + ",\"association\":" + quoted(f.association())
                + ",\"calls\":" + f.calls()
                + ",\"affectedCalls\":" + f.affectedCalls()
                + ",\"extraQueries\":" + f.extraQueries()
                + ",\"avoidableQueries\":" + f.avoidableQueries()
                + ",\"suggestion\":" + quoted(f.suggestion()) + "}";
    }

    private static String seen(Seen s) {
        return "{\"endpoint\":" + quoted(s.endpoint()) + ",\"calledFrom\":" + quoted(s.calledFrom())
                + ",\"times\":" + s.times() + "}";
    }

    static String quoted(String text) {
        if (text == null) {
            return "null";
        }
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < ' ' || c == '<' || c == '\u2028' || c == '\u2029' || Character.isSurrogate(c)) {
                out.append(String.format("\\u%04x", (int) c));
            } else {
                out.append(c);
            }
        }
        return out.append('"').toString();
    }
}
