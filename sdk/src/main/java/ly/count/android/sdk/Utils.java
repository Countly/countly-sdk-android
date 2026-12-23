package ly.count.android.sdk;

import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.os.Build;
import android.util.Base64;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONObject;

import static android.content.Context.UI_MODE_SERVICE;

public class Utils {

    /**
     * Writes a string as a JSON string value. Quotes, backslashes and control characters are escaped; every other
     * character, the slash included, stays as it is, so a URL path is not lengthened the way JSONObject.quote does.
     *
     * @param value the string to write, null writes an empty string
     * @return the value in double quotes, ready to put into JSON text
     */
    static @NonNull String jsonQuote(@Nullable String value) {
        if (value == null) {
            return "\"\"";
        }
        StringBuilder quoted = new StringBuilder(value.length() + 2);
        quoted.append('"');
        for (int a = 0; a < value.length(); a++) {
            char c = value.charAt(a);
            switch (c) {
                case '"':
                    quoted.append("\\\"");
                    break;
                case '\\':
                    quoted.append("\\\\");
                    break;
                case '\n':
                    quoted.append("\\n");
                    break;
                case '\r':
                    quoted.append("\\r");
                    break;
                case '\t':
                    quoted.append("\\t");
                    break;
                case '\b':
                    quoted.append("\\b");
                    break;
                case '\f':
                    quoted.append("\\f");
                    break;
                default:
                    if (c < 0x20) {
                        quoted.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        quoted.append(c);
                    }
                    break;
            }
        }
        quoted.append('"');
        return quoted.toString();
    }
    /**
     * This is a communication url between web views and the SDK
     */
    protected static final String COMM_URL = "https://countly_action_event";

    /**
     * Schemes that server-controlled content may neither dispatch to ACTION_VIEW nor load as a
     * WebView sub-resource, because they can read local data ("file", "content", "jar", "zip"), run
     * script ("javascript"), redirect the intent to another component ("intent"), or carry
     * attacker-authored bytes instead of a locatable resource ("data"). Used as the default denylist
     * when no scheme allow-list is set.
     */
    private static final Set<String> DANGEROUS_SCHEMES = new HashSet<>(Arrays.asList("file", "content", "javascript", "jar", "zip", "intent", "data"));

    /**
     * Scheme policy for externally-dispatched links (content overlay links, push notification links).
     * When {@code allowedSchemes} is non-empty, only those schemes are permitted (allow-list mode).
     * Otherwise any scheme except {@link #DANGEROUS_SCHEMES} is permitted (deep links such as
     * "myapp", "market", "tel", "mailto" stay allowed). A null scheme is never permitted.
     * {@code allowedSchemes} entries are expected to be lower-case; the scheme is matched case-insensitively.
     */
    public static boolean isExternalSchemeAllowed(String scheme, Set<String> allowedSchemes) {
        if (scheme == null) {
            return false;
        }
        String normalized = scheme.toLowerCase(Locale.ROOT);
        if (allowedSchemes != null && !allowedSchemes.isEmpty()) {
            return allowedSchemes.contains(normalized);
        }
        return !DANGEROUS_SCHEMES.contains(normalized);
    }

    /**
     * Whether a WebView sub-resource (image, script, stylesheet, frame) with this scheme may load.
     * "https" always loads because it is how the content itself is served, so an outbound-link
     * allow-list (which may list only a custom deep-link scheme such as "myapp") does not
     * accidentally block the page's own https assets. Every other scheme follows the same policy as
     * an outbound link.
     */
    public static boolean isWebContentSchemeAllowed(String scheme, Set<String> allowedSchemes) {
        if (scheme != null && "https".equals(scheme.toLowerCase(Locale.ROOT))) {
            return true;
        }
        return isExternalSchemeAllowed(scheme, allowedSchemes);
    }

    /**
     * Builds a lower-cased, null-safe {@link Set} of intent schemes from a user-provided list. Null
     * elements and a null list are tolerated (yielding an empty set). Shared by the content and push
     * config setters so their normalization stays identical.
     */
    @NonNull
    public static Set<String> normalizeSchemeSet(@Nullable List<String> schemes) {
        Set<String> normalized = new HashSet<>();
        if (schemes != null) {
            for (String scheme : schemes) {
                if (scheme != null) {
                    normalized.add(scheme.toLowerCase(Locale.ROOT));
                }
            }
        }
        return normalized;
    }

    /**
     * Applies the SDK's WebView security hardening (defense-in-depth) to the given settings. The
     * SDK only ever loads server-issued HTTPS content in its WebViews, so disabling local
     * file/content access closes the local-file exfiltration vector without affecting legitimate
     * content. Call this from every WebView creation site so the policy lives in one place.
     */
    public static void applyWebViewSecurityDefaults(@Nullable WebSettings settings) {
        if (settings == null) {
            return;
        }
        settings.setAllowFileAccess(false); // default true on API <= 29
        settings.setAllowContentAccess(false); // OWASP MASTG-BEST-0013
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setGeolocationEnabled(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settings.setSafeBrowsingEnabled(true);
        }
    }

    /**
     * An empty {@code text/plain} response used to neutralize a blocked WebView sub-resource. A
     * fresh instance is returned per call because the backing stream is stateful.
     */
    @NonNull
    public static WebResourceResponse blankWebResourceResponse() {
        return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
    }

    private static final ExecutorService bg = Executors.newSingleThreadExecutor();

    public static Future<?> runInBackground(Runnable runnable) {
        return bg.submit(runnable);
    }

    public static <T> Future<T> runInBackground(Callable<T> runnable) {
        return bg.submit(runnable);
    }

    /**
     * Text that UTF-8 can hold. An emoji, like many other characters, is two chars in Java; one of them without the other, as a
     * cut in the middle leaves it, becomes U+FFFD.
     *
     * @param text the text
     * @return the text, the same instance when it has no half of a character
     */
    static @NonNull String wholeCharacters(@NonNull String text) {
        StringBuilder fixed = null;
        int i = 0;
        while (i < text.length()) {
            // a char that is one half by itself comes back as it is, a whole character as one number above the halves
            int character = text.codePointAt(i);
            if (character >= Character.MIN_SURROGATE && character <= Character.MAX_SURROGATE) {
                if (fixed == null) {
                    fixed = new StringBuilder(text);
                }
                fixed.setCharAt(i, '\uFFFD');
            }
            i += Character.charCount(character);
        }
        return fixed == null ? text : fixed.toString();
    }

    /**
     * The text of a JSON object. Android has none for an object with NaN or an infinity in it, because JSON can not hold them:
     * they are left out then, however deep they are.
     *
     * @param json the object, it stays as it is
     * @param L the logger
     * @return its text
     */
    static @NonNull String jsonText(@NonNull JSONObject json, @NonNull ModuleLog L) {
        String text = json.toString();
        if (text != null) {
            return text;
        }
        L.w("[Utils] jsonText, a number that is not finite is left out");
        L.trackLogCode("w206");
        return finiteCopy(json).toString();
    }

    /**
     * @param value a value in a JSON object or a JSON array
     * @return true for NaN and the infinities, which JSON can not hold
     */
    private static boolean isNotFinite(@Nullable Object value) {
        if (!(value instanceof Double || value instanceof Float)) {
            return false;
        }
        double number = ((Number) value).doubleValue();
        return Double.isNaN(number) || Double.isInfinite(number);
    }

    /**
     * @param json a JSON object, a JSON array or a value in one
     * @return a copy without the numbers that are not finite
     */
    private static @NonNull Object finiteCopy(@NonNull Object json) {
        if (json instanceof JSONObject) {
            Map<String, Object> kept = new HashMap<>();
            for (Iterator<String> names = ((JSONObject) json).keys(); names.hasNext(); ) {
                String name = names.next();
                Object value = ((JSONObject) json).opt(name);
                if (name != null && value != null && !isNotFinite(value)) {
                    kept.put(name, finiteCopy(value));
                }
            }
            return new JSONObject(kept);
        }
        if (json instanceof JSONArray) {
            List<Object> kept = new ArrayList<>();
            for (int i = 0; i < ((JSONArray) json).length(); i++) {
                Object item = ((JSONArray) json).isNull(i) ? JSONObject.NULL : ((JSONArray) json).opt(i);
                if (!isNotFinite(item)) {
                    kept.add(finiteCopy(item));
                }
            }
            return new JSONArray(kept);
        }
        return json;
    }

    /**
     * Joins all the strings in the specified collection into a single string with the specified delimiter.
     * Used in countlyStore
     */
    static String joinCountlyStore(@NonNull final List<String> collection, @NonNull final String delimiter) {
        int targetCapacity = collection.size() == 0 ? 0 : collection.size() * collection.get(0).length();
        final StringBuilder builder = new StringBuilder(targetCapacity);

        int i = 0;
        for (String s : collection) {
            builder.append(s);
            if (++i < collection.size()) {
                builder.append(delimiter);
            }
        }

        return builder.toString();
    }

    static String joinCountlyStore_reworked(@NonNull final List<String> collection, @NonNull final String delimiter) {
        return joinCountlyStore_reworked(collection, delimiter, 0);
    }

    /**
     * Joins all the strings in the specified collection into a single string with the specified delimiter.
     * Used in countlyStore
     * todo: Add tests for this
     */
    static String joinCountlyStore_reworked(@NonNull final List<String> collection, @NonNull final String delimiter, int startingEntry) {
        int cSize = collection.size();
        int targetCapacity;
        if (cSize == 0) {
            targetCapacity = 0;
        } else if (cSize == 1) {
            targetCapacity = cSize * collection.get(0).length();
        } else {
            targetCapacity = cSize * collection.get(0).length() + (cSize * delimiter.length());
        }

        final StringBuilder builder = new StringBuilder(targetCapacity);

        int i = startingEntry;
        for (int a = startingEntry; a < cSize; a++) {
            builder.append(collection.get(a));
            if (++i < cSize) {
                builder.append(delimiter);
            }
        }

        return builder.toString();
    }

    static String joinCountlyStoreArray_reworked(@NonNull final String[] collection, @NonNull final String delimiter) {
        return joinCountlyStoreArray_reworked(collection, delimiter, 0);
    }

    /**
     * todo: Add tests for this
     *
     * @param collection
     * @param delimiter
     * @param startingEntry
     * @return
     */
    static String joinCountlyStoreArray_reworked(@NonNull final String[] collection, @NonNull final String delimiter, int startingEntry) {
        int cSize = collection.length;
        int targetCapacity;
        if (cSize == 0) {
            targetCapacity = 0;
        } else if (cSize == 1) {
            targetCapacity = cSize * collection[0].length();
        } else {
            targetCapacity = cSize * collection[0].length() + (cSize * delimiter.length());
        }

        final StringBuilder builder = new StringBuilder(targetCapacity);

        int i = startingEntry;
        for (int a = startingEntry; a < cSize; a++) {
            builder.append(collection[a]);
            if (++i < cSize) {
                builder.append(delimiter);
            }
        }

        return builder.toString();
    }

    /**
     * StringUtils.isEmpty replacement.
     *
     * @param str string to check
     * @return true if null or empty string, false otherwise
     */
    public static boolean isNullOrEmpty(String str) {
        return str == null || "".equals(str);
    }

    /**
     * StringUtils.isNotEmpty replacement.
     *
     * @param str string to check
     * @return false if null or empty string, true otherwise
     */
    public static boolean isNotNullOrEmpty(String str) {
        return !isNullOrEmpty(str);
    }

    /**
     * Determine whether the host app is built as a debuggable build.
     * A non-debuggable build is what a production/release flavor produces.
     *
     * @param context any context belonging to the host app
     * @return true if the app is flagged debuggable, false if it is a production build
     * or the debuggable state can not be determined
     */
    public static boolean isAppInDebuggableMode(@NonNull Context context) {
        try {
            return (context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Read stream into a byte array
     * <p>
     * Kept for source compatibility - this is public API and nothing inside the SDK calls it any more. It uses
     * a silent logger, so a read failure is not reported anywhere; prefer {@link #readStream(InputStream, ModuleLog)}.
     *
     * @param stream input to read
     * @return stream contents or {@code null} in case of error
     */
    public static byte[] readStream(InputStream stream) {
        return readStream(stream, new ModuleLog());
    }

    public static byte[] readStream(InputStream stream, @NonNull ModuleLog L) {
        if (stream == null) {
            return null;
        }

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            byte[] buffer = new byte[1024];
            int len = 0;
            while ((len = stream.read(buffer)) != -1) {
                bytes.write(buffer, 0, len);
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            L.e("Couldn't read stream: " + e);
            return null;
        } finally {
            try {
                bytes.close();
                stream.close();
            } catch (Throwable ignored) {
            }
        }
    }

    static String inputStreamToString(InputStream stream, @NonNull ModuleLog L) {
        BufferedReader br = new BufferedReader(new InputStreamReader(stream));

        StringBuilder sbRes = new StringBuilder();

        while (true) {
            String streamLine;
            try {
                streamLine = br.readLine();
            } catch (IOException e) {
                L.e("", e);
                break;
            }

            if (streamLine == null) {
                break;
            }

            if (sbRes.length() > 0) {
                //if it's not empty then there has been a previous line
                sbRes.append("\n");
            }

            sbRes.append(streamLine);
        }

        return sbRes.toString();
    }

    /**
     * Creates a crypto-safe SHA-256 hashed random value
     *
     * @return returns a random string value
     */
    public static String safeRandomVal() {
        long timestamp = System.currentTimeMillis();
        SecureRandom random = new SecureRandom();
        byte[] value = new byte[6];
        random.nextBytes(value);
        String b64Value = Base64.encodeToString(value, Base64.NO_WRAP);
        return b64Value + timestamp;
    }

    //https://stackoverflow.com/a/40310535

    /**
     * Used for detecting if current device is a tablet of phone
     */
    static boolean isDeviceTablet(Context context) {
        if (context == null) {
            return false;
        }

        return (context.getResources().getConfiguration().screenLayout & Configuration.SCREENLAYOUT_SIZE_MASK) >= Configuration.SCREENLAYOUT_SIZE_LARGE;
    }

    /**
     * Used for detecting if device is a tv
     *
     * @return
     */
    @SuppressWarnings("RedundantIfStatement")
    static boolean isDeviceTv(Context context) {
        if (context == null) {
            return false;
        }

        UiModeManager uiModeManager = (UiModeManager) context.getSystemService(UI_MODE_SERVICE);

        if (uiModeManager == null) {
            return false;
        }

        if (uiModeManager.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) {
            return true;
        } else {
            return false;
        }
    }

    /**
     * This function checks if a request is older than an accepted duration.
     * As the expected duration you should use the developer provided 'dropAgeHours'
     *
     * @param request request string to check
     * @param dropAgeHours oldness threshold (in hours)
     * @return true if old, false if not
     */
    public static boolean isRequestTooOld(@NonNull final String request, final int dropAgeHours, @NonNull final String messagePrefix, final @NonNull ModuleLog L) {
        if (dropAgeHours <= 0) {
            L.v(messagePrefix + " isRequestTooOld, No request drop age set. Request will bypass age checks");
            return false;
        }

        // starting index
        int timestampStartIndex = request.indexOf("&timestamp=");

        if (timestampStartIndex == -1) {
            L.w(messagePrefix + " isRequestTooOld, No timestamp in request");
            return false;
        }

        try {
            // starting index +11 gets to the end of the tag and then +13 to get timestamp
            long requestTimestampMs = Long.parseLong(request.substring(timestampStartIndex + 11, timestampStartIndex + 24));

            // calculate the threshold timestamp by subtracting dropAgeHours from the current time
            long thresholdTimestampMs = UtilsTime.currentTimestampMs() - (dropAgeHours * 3_600_000L); // 1 hour = 3600000 milliseconds

            // check if the request's timestamp is older than the threshold
            boolean result = requestTimestampMs < thresholdTimestampMs;

            if (result) {
                long timeGapMs = thresholdTimestampMs - requestTimestampMs;
                String message = formatTimeDifference(timeGapMs);

                L.v(messagePrefix + " isRequestTooOld, This request is " + message + " older than acceptable time frame");
            }

            return result;
        } catch (NumberFormatException e) {
            L.w(messagePrefix + " isRequestTooOld, Timestamp is not long");
            return false;
        }
    }

    /**
     * For a given milliseconds this returns a String message that gives the closest coherent timeframe back
     *
     * @param differenceMs - long milliseconds
     * @return String message
     */
    public static String formatTimeDifference(final long differenceMs) {
        long seconds = differenceMs / 1000;
        long minutes = seconds / 60;
        long hours = minutes / 60;
        long days = hours / 24;
        long months = days / 30;

        if (months > 0) {
            long remainingDays = days % 30;
            return months + " month(s) and " + remainingDays + " day(s)";
        } else if (days > 0) {
            long remainingHours = hours % 24;
            return days + " day(s) and " + remainingHours + " hour(s)";
        } else if (hours > 0) {
            return hours + " hour(s)";
        } else if (minutes > 0) {
            return minutes + " minute(s)";
        } else if (seconds > 0) {
            return seconds + " second(s)";
        } else {
            return differenceMs + " millisecond(s)";
        }
    }

    /**
     * Given a String value, it would return a part of it and the given string without that part
     * Ex. extractValueFromString("hey&a=b&c", "a=", "&") would return ["hey&c","b"]
     *
     * @param data - string value to be precessed
     * @param startStr - the string that comes just before the thing you want to extract
     * @param endStr - the string that where you would like to en your extraction
     * @return - returns a  [data, null] if no extraction. Else String[] with the (data - startStr - extractedStr) and extracted str as second item.
     */
    static String[] extractValueFromString(@NonNull String data, @NonNull String startStr, @NonNull String endStr) {
        int startingIndex = data.indexOf(startStr);
        if (startingIndex != -1) {
            // capture first part without starting str
            String initialPart = data.substring(0, startingIndex);

            // end of starting string
            startingIndex += startStr.length();

            // check if ending string exists
            int endingStrIndex = data.indexOf(endStr, startingIndex);

            // the string we are looking for is at the end
            if (endingStrIndex == -1) {
                return new String[] { initialPart, data.substring(startingIndex) };
            }

            // if ending str exists
            return new String[] { initialPart + data.substring(endingStrIndex), data.substring(startingIndex, endingStrIndex) };
        }

        // if startStr does not exist just return empty string[]
        return new String[] { data, null };
    }

    /**
     * Splits a given request into key-value pairs
     *
     * @param request - request string to be split
     * @return - returns a map of key-value pairs
     */
    public static @NonNull Map<String, String> splitIntoParams(@Nullable String request, @NonNull ModuleLog L) {
        assert L != null;

        Map<String, String> params = new HashMap<>();

        if (request == null || request.isEmpty()) {
            return params;
        }

        String[] entries = request.split("&");

        for (String entry : entries) {
            String[] parts = entry.split("=");
            if (parts.length != 2) {
                L.w("splitIntoParams, Param entry can't be split: [" + entry + "]");
                continue;
            }

            params.put(parts[0], parts[1]);
        }

        return params;
    }

    /**
     * Combines a map of key-value pairs into a request string
     * reversed version of {@link #splitIntoParams}
     *
     * @param params - map of key-value pairs
     * @return - returns a request string
     */
    public static @NonNull String combineParamsIntoRequest(@NonNull Map<String, String> params) {
        assert params != null;

        StringBuilder sb = new StringBuilder(100);

        for (Map.Entry<String, String> pair : params.entrySet()) {
            if (sb.length() > 0) {
                sb.append('&');
            }

            sb.append(pair.getKey());
            sb.append('=');
            sb.append(pair.getValue());
        }

        return sb.toString();
    }
}
