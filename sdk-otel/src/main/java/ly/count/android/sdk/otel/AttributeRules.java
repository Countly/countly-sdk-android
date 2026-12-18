package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the values the app passes into OpenTelemetry attributes: drops the types telemetry cannot carry, cuts long text,
 * and takes secrets out of URLs, also out of those in an error's text.
 */
final class AttributeRules {

    /** The most characters a stack trace or a log body keeps. */
    static final int LONG_TEXT_LIMIT = 16 * 1024;

    static final String REDACTED = "REDACTED";

    private static final Set<String> URL_ATTRIBUTES = new HashSet<>(Arrays.asList("url.full", "url.original", "http.url", "http.target"));
    private static final Set<String> ERROR_ATTRIBUTES = new HashSet<>(Arrays.asList("exception.message", "exception.stacktrace"));

    /** The names of parameters that hold a secret, in lower case and without dashes, underscores, dots and spaces. */
    private static final Set<String> SECRET_NAMES = new HashSet<>(Arrays.asList("auth", "authorization", "session", "sid", "key", "sig", "code", "otp",
        "pass", "samlresponse", "samlrequest"));

    /** How such names end, as in reset_token and x-api-key. */
    private static final String[] SECRET_ENDS = { "token", "secret", "password", "passwd", "pwd", "passcode", "passphrase", "apikey", "appkey",
        "accesskey", "accesskeyid", "privatekey", "secretkey", "authkey", "signature", "credential", "credentials", "jwt", "sessionid", "tokenhint" };

    private static final Pattern NAME_SEPARATORS = Pattern.compile("[-_. \\t]");

    /** A parameter with its name and its value. */
    private static final Pattern PARAMETER = Pattern.compile("([^=?&;#]+)=([^?&;#]+)");

    private static final Pattern USER_INFO = Pattern.compile("^([^/?#]*://)[^/?#]*@");

    /** A part of a text that can be a URL: it has no spaces, quotes or brackets. */
    private static final Pattern WORD = Pattern.compile("[^\\s\"'`<>()\\[\\]{}|]+");

    private final int countLimit;
    private final int textLimit;

    /**
     * @param countLimit the most attributes {@link #cut(Attributes)} keeps
     * @param textLimit the most characters a text value keeps
     */
    AttributeRules(int countLimit, int textLimit) {
        this.countLimit = countLimit;
        this.textLimit = textLimit;
    }

    /**
     * @param values attribute values by name, or null
     * @return the attributes they make
     */
    @NonNull Attributes toAttributes(@Nullable Map<String, ?> values) {
        if (values == null || values.isEmpty()) {
            return Attributes.empty();
        }
        AttributesBuilder builder = Attributes.builder();
        for (Map.Entry<String, ?> entry : values.entrySet()) {
            put(builder, entry.getKey(), entry.getValue());
        }
        return builder.build();
    }

    /**
     * @param key the attribute's name
     * @param value its value
     * @return the one attribute, or none when the value is not usable
     */
    @NonNull Attributes toAttributes(@Nullable String key, @Nullable Object value) {
        AttributesBuilder builder = Attributes.builder();
        put(builder, key, value);
        return builder.build();
    }

    /** @return the most attributes a span, an event, a log or a metric value keeps */
    int countLimit() {
        return countLimit;
    }

    /**
     * Keeps the first attributes up to the count limit. Spans and logs are limited by OpenTelemetry, which also counts
     * what it drops; metrics have no such limit there.
     *
     * @param attributes the attributes
     * @return at most as many as the limit allows
     */
    @NonNull Attributes cut(@NonNull Attributes attributes) {
        if (attributes.size() <= countLimit) {
            return attributes;
        }
        OtelLog.w("[AttributeRules] cut, keeping " + countLimit + " of " + attributes.size() + " attributes");
        AttributesBuilder kept = Attributes.builder();
        int[] count = { 0 };
        attributes.forEach((key, value) -> {
            count[0]++;
            if (count[0] <= countLimit) {
                putTyped(kept, key, value);
            }
        });
        return kept.build();
    }

    /**
     * @param text a name, a message or a text value
     * @return the text, cut to the text limit
     */
    @NonNull String cut(@NonNull String text) {
        return cut(text, textLimit);
    }

    /**
     * @param text a text
     * @param limit the most characters it keeps
     * @return the text, cut to the limit without splitting a character that takes two
     */
    @NonNull static String cut(@NonNull String text, int limit) {
        if (text.length() <= limit) {
            return text;
        }
        OtelLog.w("[AttributeRules] cut, keeping " + limit + " of the " + text.length() + " characters of a text");
        return text.substring(0, Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit);
    }

    /**
     * @param message what went wrong, or null
     * @return it without the secrets of the URLs in it, cut to the text limit, or an empty text
     */
    @NonNull String message(@Nullable String message) {
        return message == null ? "" : cut(redactText(message));
    }

    /**
     * Takes the credentials and the secret query and fragment parameters out of a URL.
     *
     * @param url a URL, or one without its start
     * @return the URL with "REDACTED" in their place
     */
    @NonNull static String redactUrl(@NonNull String url) {
        String withoutUser = USER_INFO.matcher(url).replaceFirst("$1" + REDACTED + "@");
        for (int i = 0; i < withoutUser.length(); i++) {
            if (withoutUser.charAt(i) == '?' || withoutUser.charAt(i) == '#') {
                return withoutUser.substring(0, i) + redactQuery(withoutUser.substring(i));
            }
        }
        return withoutUser;
    }

    /**
     * Takes the secret parameters out of a query or a fragment, which can have an OAuth answer's tokens.
     *
     * @param query the query
     * @return it with "REDACTED" in place of their values
     */
    @NonNull static String redactQuery(@NonNull String query) {
        Matcher parameter = PARAMETER.matcher(query);
        StringBuffer redacted = new StringBuffer();
        while (parameter.find()) {
            String kept = isSecret(parameter.group(1)) ? parameter.group(1) + "=" + REDACTED : parameter.group();
            parameter.appendReplacement(redacted, Matcher.quoteReplacement(kept));
        }
        return parameter.appendTail(redacted).toString();
    }

    /**
     * Takes the secrets out of every URL in a text, such as an error's message.
     *
     * @param text the text
     * @return it with "REDACTED" in their place
     */
    @NonNull static String redactText(@NonNull String text) {
        if (!hasUrlMark(text)) {
            return text;
        }
        Matcher word = WORD.matcher(text);
        StringBuffer redacted = new StringBuffer();
        while (word.find()) {
            String found = word.group();
            word.appendReplacement(redacted, Matcher.quoteReplacement(hasUrlMark(found) ? redactUrl(found) : found));
        }
        return word.appendTail(redacted).toString();
    }

    /**
     * @param text a text
     * @return true when it has a character that comes before or after the secrets of a URL
     */
    private static boolean hasUrlMark(@NonNull String text) {
        return text.indexOf('?') >= 0 || text.indexOf('#') >= 0 || text.indexOf('@') >= 0;
    }

    /**
     * @param parameter the name of a URL's parameter
     * @return true when its value usually is a secret
     */
    private static boolean isSecret(@NonNull String parameter) {
        String name = parameter;
        try {
            name = URLDecoder.decode(parameter, "UTF-8");
        } catch (IllegalArgumentException | UnsupportedEncodingException notEncoded) {
            // the name is read as it is
        }
        name = NAME_SEPARATORS.matcher(name).replaceAll("").toLowerCase(Locale.ROOT);
        if (SECRET_NAMES.contains(name)) {
            return true;
        }
        for (String end : SECRET_ENDS) {
            if (name.endsWith(end)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks a value and adds it as the attribute type it maps to.
     *
     * @param builder receives the attribute
     * @param key the attribute's name
     * @param value its value, null when not given
     */
    private void put(@NonNull AttributesBuilder builder, @Nullable String key, @Nullable Object value) {
        if (key == null || key.isEmpty()) {
            OtelLog.w("[AttributeRules] put, an attribute has no name, ignoring it");
            return;
        }
        if (value == null) {
            return;
        }
        if (value instanceof CharSequence || value instanceof Character) {
            builder.put(key, text(key, value.toString()));
        } else if (value instanceof Boolean) {
            builder.put(key, (Boolean) value);
        } else if (isWhole(value)) {
            builder.put(key, ((Number) value).longValue());
        } else if (isFraction(value)) {
            putFraction(builder, key, ((Number) value).doubleValue());
        } else if (value instanceof Collection) {
            putList(builder, key, new ArrayList<>((Collection<?>) value));
        } else {
            List<?> items = itemsOfArray(value);
            if (items != null) {
                putList(builder, key, items);
            } else {
                OtelLog.w("[AttributeRules] put, the value of [" + key + "] has an unsupported type, ignoring it");
            }
        }
    }

    /**
     * @param value a value
     * @return the items of an array of objects, whole numbers, fractions or booleans, or null when it is none
     */
    private static @Nullable List<?> itemsOfArray(@NonNull Object value) {
        if (value instanceof Object[]) {
            return Arrays.asList((Object[]) value);
        }
        List<Object> items = new ArrayList<>();
        if (value instanceof int[]) {
            for (int item : (int[]) value) {
                items.add(item);
            }
        } else if (value instanceof long[]) {
            for (long item : (long[]) value) {
                items.add(item);
            }
        } else if (value instanceof double[]) {
            for (double item : (double[]) value) {
                items.add(item);
            }
        } else if (value instanceof float[]) {
            for (float item : (float[]) value) {
                items.add(item);
            }
        } else if (value instanceof boolean[]) {
            for (boolean item : (boolean[]) value) {
                items.add(item);
            }
        } else {
            return null;
        }
        return items;
    }

    /**
     * Adds a fraction, unless it is not a finite number.
     *
     * @param builder receives the attribute
     * @param key the attribute's name
     * @param value its value
     */
    private void putFraction(@NonNull AttributesBuilder builder, @NonNull String key, double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            OtelLog.w("[AttributeRules] putFraction, the value of [" + key + "] is not a finite number, ignoring it");
            return;
        }
        builder.put(key, value);
    }

    /**
     * Puts a list as one OpenTelemetry array, which holds one type: whole numbers become fractions next to a fraction, and
     * any other mix becomes text.
     *
     * @param builder receives the attribute
     * @param key the attribute's name
     * @param items the values
     */
    private void putList(@NonNull AttributesBuilder builder, @NonNull String key, @NonNull List<?> items) {
        List<Object> usable = new ArrayList<>();
        boolean allBoolean = true;
        boolean allWhole = true;
        boolean allNumbers = true;
        for (Object item : items) {
            boolean whole = isWhole(item);
            boolean fraction = isFraction(item) && !Double.isNaN(((Number) item).doubleValue()) && !Double.isInfinite(((Number) item).doubleValue());
            boolean bool = item instanceof Boolean;
            if (!whole && !fraction && !bool && !(item instanceof CharSequence) && !(item instanceof Character)) {
                OtelLog.w("[AttributeRules] putList, a value in the list [" + key + "] is missing or unsupported, ignoring it");
                continue;
            }
            allBoolean &= bool;
            allWhole &= whole;
            allNumbers &= whole || fraction;
            usable.add(item);
        }
        if (usable.isEmpty()) {
            return;
        }
        if (allBoolean) {
            boolean[] values = new boolean[usable.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = (Boolean) usable.get(i);
            }
            builder.put(key, values);
        } else if (allWhole) {
            long[] values = new long[usable.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = ((Number) usable.get(i)).longValue();
            }
            builder.put(key, values);
        } else if (allNumbers) {
            double[] values = new double[usable.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = ((Number) usable.get(i)).doubleValue();
            }
            builder.put(key, values);
        } else {
            String[] values = new String[usable.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = text(key, usable.get(i).toString());
            }
            builder.put(key, values);
        }
    }

    /**
     * @param key the attribute's name
     * @param value its text
     * @return the text without the secrets of URLs, cut to the limit of the attribute
     */
    private @NonNull String text(@NonNull String key, @NonNull String value) {
        String safe = value;
        if (URL_ATTRIBUTES.contains(key)) {
            safe = redactUrl(value);
        } else if ("url.query".equals(key)) {
            safe = redactQuery(value);
        } else if (ERROR_ATTRIBUTES.contains(key)) {
            safe = redactText(value);
        }
        return cut(safe, "exception.stacktrace".equals(key) ? LONG_TEXT_LIMIT : textLimit);
    }

    /**
     * @param value a value or null
     * @return true for a whole number that fits a long
     */
    private static boolean isWhole(@Nullable Object value) {
        return value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte;
    }

    /**
     * @param value a value or null
     * @return true for a double or a float
     */
    private static boolean isFraction(@Nullable Object value) {
        return value instanceof Double || value instanceof Float;
    }

    /**
     * Copies an attribute that already has its type.
     *
     * @param builder receives the attribute
     * @param key the attribute's typed key
     * @param value its value, of the key's type
     */
    @SuppressWarnings("unchecked")
    static <T> void putTyped(@NonNull AttributesBuilder builder, @NonNull AttributeKey<T> key, @NonNull Object value) {
        builder.put(key, (T) value);
    }
}
