package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The screens the project hides more of, the server's "rec_scr", and what is hidden on the screen shown now. More is
 * hidden at once, less only a moment later, as the screen left behind can still be there. Main thread only.
 */
final class SessionReplayHiddenScreens {
    /** Only what the other settings hide is hidden */
    static final int NOTHING = 0;
    /** What reads as an email, a card number, an IBAN or a phone number is hidden too */
    static final int SENSITIVE = 1;
    /** Every text is hidden but for its start or its end */
    static final int PART = 2;
    /** Every text is hidden */
    static final int TEXT = 3;
    /** The screen is not recorded */
    static final int ALL = 4;
    /** A screen can be drawn this much before or after the app names it */
    static final long CHANGE_MS = 1000;
    private static final int MAX_RULES = 50;
    /** What a rule can hide, as the server names it, each at the place of its value above */
    private static final List<String> LEVELS = Arrays.asList("", "sensitive", "partial", "text", "all");

    /** What is hidden on the screens a pattern names */
    static final class Rule {
        final String pattern;
        final int hides;

        Rule(@NonNull String pattern, int hides) {
            this.pattern = pattern;
            this.hides = hides;
        }
    }

    private int held = NOTHING;
    private long lessSince = -1;

    private static int hidesOf(@Nullable Object level) {
        int hides = LEVELS.indexOf(level);
        return hides > NOTHING ? hides : ALL;
    }

    /** What a rule hides, as the server names it */
    @NonNull static String levelOf(@NonNull Rule rule) {
        return LEVELS.get(rule.hides);
    }

    /**
     * The rules the server sent. What is none is left out, and something to hide this version does not know counts as all.
     *
     * @param value the list, or null for none
     * @return the rules
     */
    @NonNull static List<Rule> rulesOf(@Nullable JSONArray value) {
        List<Rule> rules = new ArrayList<>();
        for (int index = 0; value != null && index < value.length() && rules.size() < MAX_RULES; index++) {
            JSONObject rule = value.optJSONObject(index);
            Object pattern = rule != null ? rule.opt("v") : null;
            if (pattern instanceof String && !((String) pattern).isEmpty()) {
                rules.add(new Rule((String) pattern, hidesOf(rule.opt("m"))));
            }
        }
        return rules;
    }

    /**
     * The most a rule hides on a screen. A screen without a name can be any of them, so what they hide of texts is hidden.
     *
     * @param rules the rules
     * @param names the names of what is on the screen
     * @return what is hidden
     */
    static int hiddenOn(@NonNull List<Rule> rules, @NonNull List<String> names) {
        int most = NOTHING;
        for (Rule rule : rules) {
            if (names.isEmpty()) {
                most = Math.max(most, Math.min(rule.hides, TEXT));
            }
            for (String name : names) {
                if (rule.hides > most && SessionReplayRules.namesScreen(rule.pattern, name)) {
                    most = rule.hides;
                }
            }
        }
        return most;
    }

    /**
     * Whether rules hide everything other ones do.
     *
     * @param rules the rules
     * @param wanted the other ones
     * @return false when something the others hide is not hidden
     */
    static boolean hideAsMuchAs(@NonNull List<Rule> rules, @NonNull List<Rule> wanted) {
        for (Rule want : wanted) {
            boolean hidden = false;
            for (Rule rule : rules) {
                hidden = hidden || rule.pattern.equals(want.pattern) && rule.hides >= want.hides;
            }
            if (!hidden) {
                return false;
            }
        }
        return true;
    }

    /**
     * What is hidden now.
     *
     * @param rules the rules
     * @param names the names of what is on the screen
     * @param now the time, in milliseconds
     * @return what is hidden
     */
    int follow(@NonNull List<Rule> rules, @NonNull List<String> names, long now) {
        int hides = hiddenOn(rules, names);
        if (hides >= held || lessSince >= 0 && now - lessSince >= CHANGE_MS) {
            held = hides;
            lessSince = -1;
        } else if (lessSince < 0) {
            lessSince = now;
        }
        return held;
    }

    /**
     * Starts anew.
     *
     * @param before what the screen before hides, which can still be there
     */
    void reset(int before) {
        held = before;
        lessSince = -1;
    }
}
