package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * How Session Replay records, given to {@link CountlySessionReplay#enable(ly.count.android.sdk.CountlyConfig, SessionReplayConfig)},
 * which reads it once. The SDK behavior settings on the server have the same settings. What is set there is used in place of
 * the option here. A value that is not valid is ignored with a warning in the log, and the value before stays.
 */
public class SessionReplayConfig {
    /** What is hidden of the texts on the screens. What a user types is hidden at every level. */
    public enum MaskingLevel {
        /** Only what a user types */
        INPUTS,
        /** Emails, card numbers, IBANs and phone numbers, which are recorded only as what they are, such as "[email]" */
        SENSITIVE,
        /** Every text but its start or its end, see {@link SessionReplayConfig#setShownPart(ShownPart)} */
        PARTIAL,
        /** Every text */
        STRICT
    }

    /** The part of a text that shows at the level {@link MaskingLevel#PARTIAL} */
    public enum ShownPart {
        /** The start of the text */
        START,
        /** The end of the text */
        END
    }

    /** The options the app set, by the keys and with the values the server has for the same settings */
    JSONObject options = new JSONObject();
    /** What the log says of the values that are not valid */
    final List<String> warnings = new ArrayList<>();

    /**
     * Records the screens for the triggers, unless the server turns recording off. Without this call the server has to turn
     * it on. A Behaviour study records by itself.
     *
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig enableRecording() {
        return set("rec", true);
    }

    /**
     * Sets what is hidden of the texts on every screen. The default is {@link MaskingLevel#SENSITIVE}.
     *
     * @param level the level
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig setMaskingLevel(@Nullable MaskingLevel level) {
        return level != null ? set("rec_mask", wordOf(level)) : ignore("setMaskingLevel", "the level is missing", null);
    }

    /**
     * Sets the part of a text that shows where the level is {@link MaskingLevel#PARTIAL}. The default is its start.
     *
     * @param part the part
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig setShownPart(@Nullable ShownPart part) {
        return part != null ? set("rec_part", wordOf(part)) : ignore("setShownPart", "the part is missing", null);
    }

    /**
     * Hides more of the texts on a screen than on the others. A screen goes by the name of its view, or of its activity when
     * views are not tracked. When it is named more than once, the call that hides the most counts. At most 50 screens can be
     * named, those of {@link #blockScreen(String)} included.
     *
     * @param screen the name of the screen, in which "*" stands for any text
     * @param level what is hidden on it. {@link MaskingLevel#INPUTS} hides nothing more and is not valid. Without a level the
     * screen is blocked.
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig maskScreen(@Nullable String screen, @Nullable MaskingLevel level) {
        if (level == MaskingLevel.INPUTS) {
            return ignore("maskScreen", "the level hides nothing more on a screen", level);
        }
        if (level == null) {
            warnings.add("maskScreen, the level is missing, so the screen is blocked, value: [" + screen + "]");
            return blockScreen(screen);
        }
        return addScreen("maskScreen", screen, level == MaskingLevel.STRICT ? "text" : wordOf(level));
    }

    /**
     * Records nothing of a screen but an empty box in its place, without the touches. {@link #maskScreen(String, MaskingLevel)}
     * says how a screen is named.
     *
     * @param screen the name of the screen, in which "*" stands for any text
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig blockScreen(@Nullable String screen) {
        return addScreen("blockScreen", screen, "all");
    }

    /**
     * Sets the share of the devices whose screens are recorded for the triggers. The default is all of them.
     *
     * @param share the share, from 0 for none to 1 for all
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig setSampleRate(double share) {
        return setNumber("setSampleRate", "rec_sr", share, 0, 1);
    }

    /**
     * Sets how far before its trigger a recording starts. The default is 40 seconds.
     *
     * @param seconds the seconds, from 5 to 600
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig setSecondsBeforeTrigger(int seconds) {
        return setNumber("setSecondsBeforeTrigger", "rec_w", seconds, 5, 600);
    }

    /**
     * Sets how long a recording goes on after its trigger. The default is 10 seconds.
     *
     * @param seconds the seconds, from 0 to 600
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig setSecondsAfterTrigger(int seconds) {
        return setNumber("setSecondsAfterTrigger", "rec_a", seconds, 0, 600);
    }

    /**
     * Sets how long a recording can go on after its trigger at most. The default is 300 seconds.
     *
     * @param seconds the seconds, from 10 to 3600
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig setMaxDuration(int seconds) {
        return setNumber("setMaxDuration", "rec_md", seconds, 10, 3600);
    }

    /**
     * Sets how large a recording can be before it is compressed. The oldest part of a larger one is left out. The default is
     * 2000000 bytes.
     *
     * @param bytes the bytes, from 100000 to 50000000
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig setMaxBytes(int bytes) {
        return setNumber("setMaxBytes", "rec_mb", bytes, 100_000, 50_000_000);
    }

    /**
     * Sets how many recordings the triggers can make on a device in a day. The default is 10.
     *
     * @param recordings the recordings, from 1 to 1000
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig setMaxPerDay(int recordings) {
        return setNumber("setMaxPerDay", "rec_pd", recordings, 1, 1000);
    }

    /**
     * Sets which recorded errors trigger a recording. By default all of them do.
     *
     * @param fatal whether unhandled errors do
     * @param nonfatal whether handled errors do
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig setTriggerCrashes(boolean fatal, boolean nonfatal) {
        return set("rec_tcf", fatal).set("rec_tcn", nonfatal);
    }

    /**
     * Sets the events that trigger a recording, in place of the ones before. By default none does.
     *
     * @param keys the keys of the events
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig setTriggerEvents(@Nullable List<String> keys) {
        return setNames("setTriggerEvents", "rec_te", keys);
    }

    /**
     * Sets the views that trigger a recording when they are started, in place of the ones before. By default none does.
     *
     * @param names the names of the views
     * @return this config, to chain calls
     */
    public synchronized SessionReplayConfig setTriggerViews(@Nullable List<String> names) {
        return setNames("setTriggerViews", "rec_tv", names);
    }

    /** The options as they are now, which later calls on this config do not change */
    @NonNull synchronized SessionReplayConfig copy() {
        SessionReplayConfig copy = new SessionReplayConfig();
        try {
            copy.options = new JSONObject(options.toString());
        } catch (JSONException ignored) {
            // what was written as JSON can be read
        }
        copy.warnings.addAll(warnings);
        return copy;
    }

    /** A value as the server names it */
    @NonNull private static String wordOf(@NonNull Enum<?> value) {
        return value.name().toLowerCase(Locale.US);
    }

    /** Keeps an option, by the key of the setting on the server */
    @NonNull private SessionReplayConfig set(@NonNull String key, @NonNull Object value) {
        try {
            options.put(key, value);
        } catch (JSONException ignored) {
            // a value that was checked always goes in
        }
        return this;
    }

    /**
     * Keeps a value that is not valid out of the options.
     *
     * @param caller the name of the call
     * @param reason why it is not valid
     * @param value the value
     */
    @NonNull private SessionReplayConfig ignore(@NonNull String caller, @NonNull String reason, @Nullable Object value) {
        warnings.add(caller + ", omitting the call, " + reason + ", value: [" + value + "]");
        return this;
    }

    /** Keeps a number that is in the range the server allows for the same setting, which NaN never is */
    @NonNull private SessionReplayConfig setNumber(@NonNull String caller, @NonNull String key, @NonNull Number number, int least, int most) {
        boolean isInRange = number.doubleValue() >= least && number.doubleValue() <= most;
        return isInRange ? set(key, number) : ignore(caller, "the value has to be from " + least + " to " + most, number);
    }

    /** Keeps the names of triggers, without those that are empty */
    @NonNull private SessionReplayConfig setNames(@NonNull String caller, @NonNull String key, @Nullable List<String> names) {
        if (names == null) {
            return ignore(caller, "the list is missing", null);
        }
        JSONArray kept = new JSONArray();
        for (Object name : names) {
            if (name instanceof String && !((String) name).isEmpty()) {
                kept.put(name);
            }
        }
        if (kept.length() < names.size()) {
            warnings.add(caller + ", empty names are left out, value: [" + names + "]");
        }
        return set(key, kept);
    }

    /** Names one more screen that hides more */
    @NonNull private SessionReplayConfig addScreen(@NonNull String caller, @Nullable String screen, @NonNull String hides) {
        if (screen == null || screen.isEmpty()) {
            return ignore(caller, "the screen has no name", screen);
        }
        JSONArray screens = options.has("rec_scr") ? options.optJSONArray("rec_scr") : new JSONArray();
        if (screens.length() >= SessionReplayHiddenScreens.MAX_RULES) {
            return ignore(caller, "at most " + SessionReplayHiddenScreens.MAX_RULES + " screens can be named", screen);
        }
        try {
            screens.put(new JSONObject().put("v", screen).put("m", hides));
        } catch (JSONException ignored) {
            // a text always goes in
        }
        return set("rec_scr", screens);
    }
}
