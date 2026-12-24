package io.fetchwise;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/**
 * Sees every statement before Hibernate runs it. It counts those of a {@link Trial} and refuses the ones
 * that write, because a replay may only read. It remembers that a normal request wrote, so that this
 * request is never replayed. Statements that don't go through Hibernate are not seen.
 * It also passes the reading ones on to {@link RepeatedQueries}.
 */
final class TrialInspector implements StatementInspector {

    private static final Pattern COMMENTS = Pattern.compile("^(\\s|/\\*.*?\\*/|--[^\\n]*\\n)+", Pattern.DOTALL);
    private static final Pattern WRITING = Pattern.compile("\\b(insert|update|delete|merge)\\b");

    /** The application's own inspector, or null. */
    private final transient StatementInspector own;

    /** Is given each statement that reads, outside a trial. */
    private transient volatile Consumer<String> reads = sql -> { };

    /** Is given the trial before each of its statements. Its session may never see a repository call. */
    private transient volatile Consumer<Trial> trials = trial -> { };

    void listen(Consumer<String> readListener, Consumer<Trial> trialListener) {
        reads = readListener;
        trials = trialListener;
    }

    TrialInspector(StatementInspector own) {
        this.own = own;
    }

    @Override
    public String inspect(String sql) {
        Trial trial = Trial.current();
        if (trial != null) {
            if (writes(sql)) {
                trial.triedToWrite = true;
                throw new IllegalStateException("fetchwise replays only read; refused: " + firstWord(sql));
            }
            trial.statements++;
            trials.accept(trial);
        } else {
            Watch watch = Watch.current();
            if (watch != null) {
                watch.statements++;
                watch.wrote |= writes(sql);
            }
            if (!writes(sql)) {
                reads.accept(sql);
            }
        }
        return own == null ? sql : own.inspect(sql);
    }

    /** Anything but a plain select counts as writing. A {@code with} can start either. */
    static boolean writes(String sql) {
        String first = firstWord(sql);
        return !first.equals("select")
                && !(first.equals("with") && !WRITING.matcher(sql.toLowerCase(Locale.ROOT)).find());
    }

    private static String firstWord(String sql) {
        String s = COMMENTS.matcher(sql).replaceFirst("");
        int end = 0;
        while (end < s.length() && (Character.isLetter(s.charAt(end)) || end == 0 && s.charAt(0) == '(')) {
            end++;
        }
        return s.substring(0, end).replace("(", "").toLowerCase(Locale.ROOT);
    }
}
