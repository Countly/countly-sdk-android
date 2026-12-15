package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the values the app passes into OpenTelemetry attributes: drops the types telemetry cannot carry, cuts long text,
 * and takes secrets out of the attributes that hold a URL.
 */
final class AttributeRules {

    /** The most characters a stack trace or a log body keeps. */
    static final int LONG_TEXT_LIMIT = 16 * 1024;

    static final String REDACTED = "REDACTED";

    private static final Set<String> URL_ATTRIBUTES = new HashSet<>(Arrays.asList("url.full", "url.query", "url.original", "http.url", "http.target"));

    private static final Pattern SECRET_PARAMETER = Pattern.compile(
        "(^|[?&;#])((?:app_?key|api_?key|key|[a-z]*_?token|password|passwd|pwd|secret|client_?secret|sig|signature|authorization"
            + "|AWSAccessKeyId|X-Amz-(?:Signature|Credential|Security-Token)|X-Goog-(?:Signature|Credential))=)[^&;#]*",
        Pattern.CASE_INSENSITIVE);

    private static final Pattern USER_INFO = Pattern.compile("^([a-z][a-z0-9+.-]*://)[^/?#]*@", Pattern.CASE_INSENSITIVE);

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
     * Takes the credentials and the secret query and fragment parameters out of a URL.
     *
     * @param url a URL, or only its query
     * @return the URL with "REDACTED" in their place
     */
    @NonNull static String redactUrl(@NonNull String url) {
        Matcher userInfo = USER_INFO.matcher(url);
        String withoutUser = userInfo.find() ? userInfo.replaceFirst("$1" + REDACTED + "@") : url;
        return SECRET_PARAMETER.matcher(withoutUser).replaceAll("$1$2" + REDACTED);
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
     * @return the text without the secrets of a URL, cut to the limit of the attribute
     */
    private @NonNull String text(@NonNull String key, @NonNull String value) {
        if ("exception.stacktrace".equals(key)) {
            return cut(value, LONG_TEXT_LIMIT);
        }
        return cut(URL_ATTRIBUTES.contains(key) ? redactUrl(value) : value);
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
    private static <T> void putTyped(@NonNull AttributesBuilder builder, @NonNull AttributeKey<T> key, @NonNull Object value) {
        builder.put(key, (T) value);
    }
}
