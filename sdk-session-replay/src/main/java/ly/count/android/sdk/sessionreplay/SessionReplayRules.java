package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** What the behavior settings decide without any state: which devices are sampled, and which events and screens a rule names */
final class SessionReplayRules {
    private static final int FNV_OFFSET = 0x811C9DC5;
    private static final int FNV_PRIME = 16_777_619;
    private static final double UNSIGNED_INT_RANGE = 4_294_967_296.0;

    /** Holds only static methods */
    private SessionReplayRules() {
    }

    /** A new random ID that starts with the given prefix */
    @NonNull static String randomId(@NonNull String prefix) {
        SecureRandom random = new SecureRandom();
        StringBuilder identifier = new StringBuilder(prefix);
        for (int index = 0; index < 3; index++) {
            identifier.append(String.format(Locale.US, "%08x", random.nextInt()));
        }
        return identifier.toString();
    }

    /** A number from 0 up to 1 that is always the same for a device ID, to decide whether a device is in a sample */
    static double sampleUnit(@NonNull String deviceId) {
        int hash = FNV_OFFSET;
        for (int index = 0; index < deviceId.length(); index++) {
            hash ^= deviceId.charAt(index);
            hash *= FNV_PRIME;
        }
        return (hash & 0xFFFFFFFFL) / UNSIGNED_INT_RANGE;
    }

    /** Whether a name matches a pattern in which "*" stands for any text */
    static boolean matchesScopePattern(@NonNull String name, @NonNull String pattern) {
        StringBuilder expression = new StringBuilder();
        String[] parts = pattern.split("\\*", -1);
        for (int index = 0; index < parts.length; index++) {
            if (index > 0) {
                expression.append(".*");
            }
            expression.append(Pattern.quote(parts[index]));
        }
        return Pattern.compile(expression.toString(), Pattern.DOTALL).matcher(name).matches();
    }

    /** Whether two values are equal, numbers by their value whatever their type */
    private static boolean valuesEqual(@Nullable Object value, @Nullable Object other) {
        if (value instanceof Number && other instanceof Number) {
            return ((Number) value).doubleValue() == ((Number) other).doubleValue();
        }
        return value != null && value.equals(other);
    }

    /** Whether a value meets a condition of a trigger rule: a value it equals, or an object of operators it all meets */
    static boolean matchesCondition(@Nullable Object value, @Nullable Object condition) {
        if (!(condition instanceof JSONObject)) {
            return valuesEqual(value, condition);
        }

        JSONObject operators = (JSONObject) condition;
        Iterator<String> names = operators.keys();
        while (names.hasNext()) {
            String operator = names.next();
            if (!meetsOperator(value, operator, operators.opt(operator))) {
                return false;
            }
        }
        return true;
    }

    /** Whether a value meets one operator of a condition; an operator that is not known is never met */
    private static boolean meetsOperator(@Nullable Object value, @NonNull String operator, @Nullable Object operand) {
        switch (operator) {
            case "$eq":
                return valuesEqual(value, operand);
            case "$ne":
                return !valuesEqual(value, operand);
            case "$lt":
            case "$lte":
            case "$gt":
            case "$gte":
                return value instanceof Number && operand instanceof Number
                    && meetsOrder(operator, Double.compare(((Number) value).doubleValue(), ((Number) operand).doubleValue()));
            default:
                return false;
        }
    }

    /** Whether the order of a value against an operand is the one a comparing operator asks for */
    private static boolean meetsOrder(@NonNull String operator, int order) {
        switch (operator) {
            case "$lt":
                return order < 0;
            case "$lte":
                return order <= 0;
            case "$gt":
                return order > 0;
            default:
                return order >= 0;
        }
    }

    /** Whether an event is one a trigger rule names: an event key, or a key with conditions on the segmentation */
    static boolean eventMatchesRule(@NonNull String key, @Nullable Map<String, Object> segmentation, @Nullable Object rule) {
        if (rule instanceof String) {
            return key.equals(rule);
        }
        if (!(rule instanceof JSONObject) || !key.equals(((JSONObject) rule).opt("key"))) {
            return false;
        }

        Object conditions = ((JSONObject) rule).opt("sg");
        if (conditions == null) {
            return true;
        }
        if (!(conditions instanceof JSONObject)) {
            return false;
        }

        Iterator<String> names = ((JSONObject) conditions).keys();
        while (names.hasNext()) {
            String name = names.next();
            Object value = segmentation != null ? segmentation.get(name) : null;
            if (value == null || !matchesCondition(value, ((JSONObject) conditions).opt(name))) {
                return false;
            }
        }
        return true;
    }

    /** Whether a list holds a text */
    static boolean contains(@NonNull JSONArray list, @NonNull String value) {
        for (int index = 0; index < list.length(); index++) {
            if (value.equals(list.opt(index))) {
                return true;
            }
        }
        return false;
    }
}
