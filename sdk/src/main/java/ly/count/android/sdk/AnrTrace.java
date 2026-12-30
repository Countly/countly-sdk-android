package ly.count.android.sdk;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The threads in the text Android keeps of a run that did not respond. A thread starts with a line like
 * {@code "main" prio=5 tid=1 Blocked}, its details and frames follow.
 */
final class AnrTrace {
    private static final Pattern THREAD_START = Pattern.compile("^\"(.*)\" .*\\btid=(\\d+) (\\w+)");
    private static final String MAIN_THREAD_ID = "1";
    private static final String TITLE = "Application Not Responding (ANR)";
    //package/class, the class without its package when it starts with a dot. Other values of an intent can have a slash too
    private static final Pattern COMPONENT = Pattern.compile("(?:^|[ (]|cmp=)[A-Za-z]\\w*(?:\\.\\w+)+/(?:[\\w.$]*\\.)?([\\w$]+)");
    private static final Pattern INTENT_DATA = Pattern.compile("dat=\\S* ?");

    private static final class ThreadStack {
        final String name;
        final String id;
        final String state;
        final List<String> frames = new ArrayList<>();
        String waitingToLock = "";

        ThreadStack(@NonNull String name, @NonNull String id, @NonNull String state) {
            this.name = name;
            this.id = id;
            this.state = state;
        }
    }

    private final String description;
    private ThreadStack main = null;
    private final List<ThreadStack> others = new ArrayList<>();

    AnrTrace(@NonNull ExitRecord record) {
        //the data of an intent can be a link with a token or a phone number
        description = INTENT_DATA.matcher(record.description).replaceAll("");
        ThreadStack current = null;
        for (String line : record.trace.split("\n")) {
            Matcher start = THREAD_START.matcher(line);
            if (start.find()) {
                current = new ThreadStack(start.group(1), start.group(2), start.group(3));
                if (main == null && MAIN_THREAD_ID.equals(current.id)) {
                    main = current;
                } else {
                    others.add(current);
                }
            } else if (current != null) {
                String detail = line.trim();
                if (detail.startsWith("at ")) {
                    current.frames.add(detail);
                } else if (detail.startsWith("- waiting to lock ")) {
                    current.waitingToLock = detail.substring(2);
                }
            }
        }
    }

    /**
     * The stack trace of the report. The server groups crashes by its first paragraph, so only the frames of the main thread
     * are in there, without the addresses that change from run to run. The title names the screen, service or receiver that
     * hung: the function names of a minified app change with every build, the names of its components do not.
     *
     * @param withOtherThreads whether the threads next to the main thread follow, each in a paragraph of its own
     * @param limits how many of them, and how many frames of each
     * @return the stack trace
     */
    @NonNull String stackTrace(boolean withOtherThreads, @NonNull ConfigSdkInternalLimits limits) {
        StringBuilder text = new StringBuilder(TITLE);
        Matcher component = COMPONENT.matcher(description);
        if (component.find()) {
            text.append(" in ").append(component.group(1));
        }
        if (main != null) {
            appendFrames(text, main.frames, main.frames.size());
        }
        if (withOtherThreads) {
            int added = 0;
            for (ThreadStack thread : others) {
                if (added >= limits.maxStackTraceThreadCount) {
                    break;
                }
                if (thread.frames.isEmpty()) {
                    continue;
                }
                text.append("\n\nThread ").append(thread.name).append(" (").append(thread.id).append(')');
                appendFrames(text, thread.frames, limits.maxStackTraceLinesPerThread);
                added++;
            }
        }
        return text.toString();
    }

    /**
     * What is known besides the stacks, for the log lines of the report.
     *
     * @return Android's reason, the state of the main thread and the lock it waited for, as far as the record has them
     */
    @NonNull List<String> notes() {
        List<String> notes = new ArrayList<>();
        if (!description.isEmpty()) {
            notes.add(description);
        }
        if (main != null) {
            notes.add("main thread: " + main.state);
            if (!main.waitingToLock.isEmpty()) {
                notes.add(main.waitingToLock);
            }
        }
        return notes;
    }

    private static void appendFrames(@NonNull StringBuilder text, @NonNull List<String> frames, int limit) {
        for (int i = 0; i < Math.min(frames.size(), limit); i++) {
            text.append("\n\t").append(frames.get(i));
        }
    }
}
