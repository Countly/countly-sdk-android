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

/** The settings recording follows: the defaults, with the options of the app on top, and what the server sent on top of both */
final class SessionReplaySettings {
    /** The masking levels as the server names them, each at the place of what it hides everywhere */
    private static final String[] MASKING_LEVELS = { "inputs", "sensitive", "partial", "strict" };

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
    /** An email, a card number, an IBAN or a phone number is recorded as what it is, until the settings ask for more or less */
    boolean maskSensitiveText = true;
    @NonNull List<SessionReplayHiddenScreens.Rule> hiddenScreens = Collections.emptyList();
    @Nullable JSONObject study;

    /** Whether a masking level masks every text: "strict" does, and so does one this version does not know, as it may ask for that */
    private static boolean masksAllText(@NonNull Object level) {
        return !"inputs".equals(level) && !"sensitive".equals(level) && !"partial".equals(level);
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

    /**
     * What these settings hide, by the keys of the server. It is sent with a recording, whose lists then name no screen
     * and no element by a text the recording hides.
     */
    @NonNull JSONObject told() {
        JSONObject told = new JSONObject();
        try {
            JSONArray screens = new JSONArray();
            for (SessionReplayHiddenScreens.Rule rule : hiddenScreens) {
                screens.put(new JSONObject().put("v", rule.pattern).put("m", SessionReplayHiddenScreens.levelOf(rule)));
            }
            JSONObject values = new JSONObject().put("rec_mask", MASKING_LEVELS[hidesEverywhere()]).put("rec_scr", screens);
            if (showsParts()) {
                values.put("rec_part", showsEnd ? "end" : "start");
            }
            told.put("values", values);
        } catch (JSONException ignored) {
            // a text always goes in
        }
        return told;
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

    /**
     * The settings that apply now: the defaults, with the options of the app in their place, and with what the behavior
     * settings give in place of both. A value that is not valid counts as missing.
     *
     * @param behaviorSettings the settings the server gave, or null when it gave none
     * @param options the options of the app, by the same keys, or null for none
     * @param now the time, in milliseconds
     * @return the settings
     */
    @NonNull static SessionReplaySettings resolve(@Nullable JSONObject behaviorSettings, @Nullable JSONObject options, long now) {
        SessionReplaySettings settings = options != null ? resolve(options, null, now) : new SessionReplaySettings();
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
        settings.hideAsIn(behaviorSettings);

        JSONObject study = behaviorSettings.optJSONObject("rec_st");
        if (study != null && study.opt("id") instanceof String && study.opt("until") instanceof Number && study.optLong("until") > now) {
            settings.study = study;
        }
        return settings;
    }

    /** Follows what a source of settings says of what is hidden. What it does not say stays as it is */
    private void hideAsIn(@NonNull JSONObject source) {
        Object level = source.opt("rec_mask");
        if (level instanceof String) {
            maskSensitiveText = "sensitive".equals(level);
            maskTextPart = "partial".equals(level);
            maskAllText = masksAllText(level);
        }
        Object part = source.opt("rec_part");
        if ("start".equals(part) || "end".equals(part)) {
            showsEnd = "end".equals(part);
        }
        JSONArray screens = source.optJSONArray("rec_scr");
        if (screens != null) {
            hiddenScreens = SessionReplayHiddenScreens.rulesOf(screens);
        }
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
