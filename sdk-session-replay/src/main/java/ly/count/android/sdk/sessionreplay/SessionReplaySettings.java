package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The settings recording follows: the defaults with what the server sent on top. Recording is off until the server turns it on. */
final class SessionReplaySettings {
    boolean enabled;
    double sampleRate = 1;
    long window = 40;
    long after = 10;
    long maxDuration = 300;
    long maxBytes = 2_000_000;
    long maxPerDay = 10;
    boolean crashFatal = true;
    boolean crashNonfatal = true;
    @NonNull JSONArray events = new JSONArray();
    @NonNull JSONArray views = new JSONArray();
    boolean maskAllText;
    /** Only the start of every text shows, or its end */
    boolean maskTextPart;
    /** Where a part of a text shows, for the app or on a screen, it is the end */
    boolean showsEnd;
    boolean maskSensitiveText;
    @NonNull List<SessionReplayHiddenScreens.Rule> hiddenScreens = Collections.emptyList();
    @Nullable JSONObject study;

    /** Whether a masking level masks every text: "strict" does, and so does one this version does not know, as it may ask for that */
    private static boolean masksAllText(@Nullable Object level) {
        return level instanceof String && !"inputs".equals(level) && !"none".equals(level) && !"sensitive".equals(level) && !"partial".equals(level);
    }

    /** What is hidden of the texts of every screen, one of the values of {@link SessionReplayHiddenScreens} */
    int hidesEverywhere() {
        if (maskAllText) {
            return SessionReplayHiddenScreens.TEXT;
        }
        return maskTextPart ? SessionReplayHiddenScreens.PART : maskSensitiveText ? SessionReplayHiddenScreens.SENSITIVE : SessionReplayHiddenScreens.NOTHING;
    }

    /** Whether a part of the texts shows, on some screen at least */
    boolean showsParts() {
        for (SessionReplayHiddenScreens.Rule rule : hiddenScreens) {
            if (rule.hides == SessionReplayHiddenScreens.PART) {
                return true;
            }
        }
        return maskTextPart;
    }

    /** What these settings hide, as a chunk that waits keeps it */
    @NonNull JSONObject privacy() {
        JSONObject privacy = new JSONObject();
        try {
            JSONArray rules = new JSONArray();
            for (SessionReplayHiddenScreens.Rule rule : hiddenScreens) {
                rules.put(new JSONObject().put("v", rule.pattern).put("h", rule.hides));
            }
            privacy.put("hides", hidesEverywhere()).put("parts", showsParts()).put("end", showsEnd).put("rules", rules);
        } catch (JSONException ignored) {
            // a number or a text always goes in
        }
        return privacy;
    }

    /** Whether a chunk was made with all hidden that these settings hide */
    boolean hidesNoMoreThan(@NonNull JSONObject privacy) {
        List<SessionReplayHiddenScreens.Rule> rules = new ArrayList<>();
        JSONArray had = privacy.optJSONArray("rules");
        for (int index = 0; had != null && index < had.length(); index++) {
            JSONObject rule = had.optJSONObject(index);
            if (rule != null) {
                rules.add(new SessionReplayHiddenScreens.Rule(rule.optString("v"), rule.optInt("h")));
            }
        }
        int hides = privacy.optInt("hides");
        boolean showsOther = hides < SessionReplayHiddenScreens.TEXT && showsParts() && privacy.optBoolean("parts") && showsEnd != privacy.optBoolean("end");
        return hides >= hidesEverywhere() && !showsOther && SessionReplayHiddenScreens.hideAsMuchAs(rules, hiddenScreens);
    }

    /** The settings that apply now: the defaults, with what the behavior settings give in their place */
    @NonNull static SessionReplaySettings resolve(@Nullable JSONObject behaviorSettings, boolean maskAllText, long now) {
        SessionReplaySettings settings = new SessionReplaySettings();
        settings.maskAllText = maskAllText;
        if (behaviorSettings == null) {
            return settings;
        }

        settings.sampleRate = number(behaviorSettings, "rec_sr", settings.sampleRate);
        settings.window = (long) number(behaviorSettings, "rec_w", settings.window);
        settings.after = (long) number(behaviorSettings, "rec_a", settings.after);
        settings.maxDuration = (long) number(behaviorSettings, "rec_md", settings.maxDuration);
        settings.maxBytes = (long) number(behaviorSettings, "rec_mb", settings.maxBytes);
        settings.maxPerDay = (long) number(behaviorSettings, "rec_pd", settings.maxPerDay);
        settings.enabled = flag(behaviorSettings, "rec", settings.enabled);
        settings.crashFatal = flag(behaviorSettings, "rec_tcf", settings.crashFatal);
        settings.crashNonfatal = flag(behaviorSettings, "rec_tcn", settings.crashNonfatal);

        JSONArray events = behaviorSettings.optJSONArray("rec_te");
        if (events != null) {
            settings.events = events;
        }
        JSONArray views = behaviorSettings.optJSONArray("rec_tv");
        if (views != null) {
            settings.views = views;
        }
        Object level = behaviorSettings.opt("rec_mask");
        settings.maskSensitiveText = "sensitive".equals(level);
        settings.maskTextPart = "partial".equals(level);
        settings.showsEnd = "end".equals(behaviorSettings.opt("rec_part"));
        if (masksAllText(level)) {
            settings.maskAllText = true;
        }
        settings.hiddenScreens = SessionReplayHiddenScreens.rulesOf(behaviorSettings.optJSONArray("rec_scr"));

        JSONObject study = behaviorSettings.optJSONObject("rec_st");
        if (study != null && study.opt("id") instanceof String && study.opt("until") instanceof Number && study.optLong("until") > now) {
            settings.study = study;
        }
        return settings;
    }

    /** A number of the behavior settings, or the fallback when it is missing or not a number */
    private static double number(@NonNull JSONObject source, @NonNull String key, double fallback) {
        Object value = source.opt(key);
        return value instanceof Number ? ((Number) value).doubleValue() : fallback;
    }

    /** A flag of the behavior settings, given as a boolean or a number, or the fallback when it is missing */
    private static boolean flag(@NonNull JSONObject source, @NonNull String key, boolean fallback) {
        Object value = source.opt(key);
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        return value instanceof Number ? ((Number) value).doubleValue() != 0 : fallback;
    }

    /**
     * The study that records on the view the user is on: the study, unless it is scoped to other views.
     *
     * @param viewName the view the user is on
     * @return the study, or null when there is none for this view
     */
    @Nullable JSONObject studyInScope(@NonNull String viewName) {
        JSONArray scope = study != null ? study.optJSONArray("scope") : null;
        if (study == null || scope == null || scope.length() == 0) {
            return study;
        }
        for (int index = 0; index < scope.length(); index++) {
            Object pattern = scope.opt(index);
            if (pattern instanceof String && SessionReplayRules.matchesScopePattern(viewName, (String) pattern)) {
                return study;
            }
        }
        return null;
    }

    /**
     * Whether an event the app recorded triggers a recording.
     *
     * @param key the key of the event
     * @param segmentation the segmentation of the event, or null for none
     * @return whether a rule of the settings names it
     */
    boolean triggersOnEvent(@NonNull String key, @Nullable Map<String, Object> segmentation) {
        for (int index = 0; index < events.length(); index++) {
            if (SessionReplayRules.eventMatchesRule(key, segmentation, events.opt(index))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether an error the app recorded triggers a recording.
     *
     * @param isFatal whether the error ended the app
     * @return whether the settings ask for a recording of such an error
     */
    boolean triggersOnError(boolean isFatal) {
        return isFatal ? crashFatal : crashNonfatal;
    }
}
