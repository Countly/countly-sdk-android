package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;

public class UtilsInternalLimits {

    private UtilsInternalLimits() {
    }

    /**
     * This function is intended to be used to truncate the length of a key to a certain limit.
     * It is used to ensure that the key length does not exceed the limit set by the SDK.
     * If the key length exceeds the limit, the key is truncated to the limit.
     * If the key length is less than or equal to the limit, the key is returned as is.
     * Used truncate method is substring. from 0 to limit.
     * <pre>
     * Intended to be used for those:
     * - event names
     * - view names
     * - custom trace key name (APM)
     * - custom metric key (APM)
     * - segmentation key (for all features)
     * - custom user property
     * - custom user property keys that are used for property modifiers (mul, push, pull, set, increment, etc)
     * </pre>
     *
     * @param key to truncate
     * @param limit to truncate to
     * @param L logger
     * @return truncated key
     */
    protected static String truncateKeyLength(@Nullable String key, final int limit, @NonNull ModuleLog L, @NonNull String tag) {
        return truncateString(key, limit, L, tag + ": [UtilsSdkInternalLimits] truncateKeyLength", "w201");
    }

    /**
     * Limits the size of all values in our key-value pairs.
     * "Value" fields include:
     * <pre>
     * - segmentation value in case of strings (for all features)
     * - custom user property string value
     * - user profile named key (username, email, etc) string values. Except the "picture" field, which has a limit of 4096 chars
     * - custom user property modifier string values. For example, for modifiers like "push," "pull," "setOnce", etc.
     * - breadcrumb text
     * - manual feedback widget reporting fields (reported as an event)
     * - rating widget response (reported as an event)
     * </pre>
     *
     * @param value to truncate
     * @param limit to truncate to
     * @param L logger
     * @return truncated key
     */
    protected static String truncateValueSize(@Nullable String value, final int limit, @NonNull ModuleLog L, @NonNull String tag) {
        return truncateString(value, limit, L, tag + ": [UtilsSdkInternalLimits] truncateValueSize", "w202");
    }

    /**
     * Cuts a string to the limit with a warning, and records the given health check log code when it was cut. A character of two
     * chars, such as an emoji, is kept or left out as a whole.
     *
     * @param value the string to cut
     * @param limit the maximum length
     * @param L logger
     * @param tag tag to use in logs
     * @param logCode the log code of the cut, or null to record none
     * @return the string, cut to the limit when it was longer
     */
    private static String truncateString(@Nullable String value, final int limit, @NonNull ModuleLog L, @NonNull String tag, @Nullable String logCode) {
        assert limit >= 1;
        assert tag != null;
        assert L != null;

        if (value == null) {
            L.d(tag + ", value is null, returning");
            return value;
        }

        if (value.isEmpty()) {
            L.d(tag + ", value is empty, returning");
            return value;
        }

        assert value != null;

        if (value.length() > limit) {
            String truncatedValue = cut(value, limit);
            L.w(tag + ", Value length exceeds limit of " + limit + " characters. Truncating value to " + limit + " characters. Truncated to " + truncatedValue);
            if (logCode != null) {
                L.trackLogCode(logCode);
            }
            return truncatedValue;
        }
        return value;
    }

    /**
     * Cuts a string to the limit, without a line in the log. A character of two chars, such as an emoji, is kept or left out as a
     * whole.
     *
     * @param value the string to cut
     * @param limit the maximum length
     * @return the string, cut to the limit when it was longer
     */
    static @NonNull String cut(@NonNull String value, final int limit) {
        if (value.length() <= limit) {
            return value;
        }
        boolean insideCharacter = limit > 1 && Character.isHighSurrogate(value.charAt(limit - 1)) && Character.isLowSurrogate(value.charAt(limit));
        return value.substring(0, insideCharacter ? limit - 1 : limit);
    }

    /**
     * This function is intended to be used with truncating map keys
     * Uses truncateKeyLength to truncate keys in a map to a certain limit.
     *
     * @param map to truncate keys
     * @param limit to truncate keys to
     * @param L logger
     * @param <T> type of map value
     */
    protected static <T> void truncateSegmentationKeys(@Nullable Map<String, T> map, final int limit, @NonNull ModuleLog L, @NonNull String tag) {
        assert limit >= 1;
        assert L != null;
        assert tag != null;

        if (map == null) {
            L.d(tag + ": [UtilsSdkInternalLimits] truncateMapKeys, map is null, returning");
            return;
        }

        if (map.isEmpty()) {
            L.d(tag + ": [UtilsSdkInternalLimits] truncateMapKeys, map is empty, returning");
            return;
        }

        assert map != null;

        L.v(tag + ": [UtilsSdkInternalLimits] truncateMapKeys, map:[" + map + "]");
        // Replacing keys in a map is not safe, so we create a new map and put them after
        Map<String, T> gonnaReplace = new ConcurrentHashMap<>();
        List<String> gonnaRemove = new ArrayList<>();

        for (Map.Entry<String, T> entry : map.entrySet()) {
            String truncatedKey = truncateKeyLength(entry.getKey(), limit, L, tag);
            if (!truncatedKey.equals(entry.getKey())) {
                // add truncated key
                gonnaReplace.put(truncatedKey, entry.getValue());
                // remove not truncated key
                gonnaRemove.add(entry.getKey());
            }
        }

        for (String key : gonnaRemove) {
            map.remove(key);
        }

        map.putAll(gonnaReplace);
    }

    protected static void truncateSegmentationKeysValues(@NonNull Map<String, Object> segmentation, @NonNull ConfigSdkInternalLimits limitsConfig, @NonNull ModuleLog L, @NonNull String tag) {
        assert segmentation != null;
        assert limitsConfig != null;
        assert L != null;
        assert tag != null;

        L.v(tag + ": [UtilsSdkInternalLimits] truncateMapKeys, segmentation:[" + segmentation + "]");
        // Replacing keys in a map is not safe, so we create a new map and put them after
        Iterator<Map.Entry<String, Object>> iterator = segmentation.entrySet().iterator();
        Map<String, Object> gonnaReplace = new ConcurrentHashMap<>();

        while (iterator.hasNext()) {
            Map.Entry<String, Object> entry = iterator.next();
            String truncatedKey = truncateKeyLength(entry.getKey(), limitsConfig.maxKeyLength, L, tag);
            Object value = entry.getValue();

            if (!isSupportedDataType(value)) {
                L.w(tag + ": [UtilsSdkInternalLimits] truncateSegmentationKeysValues, removing the value of an unsupported type, key:[" + entry.getKey() + "] type:[" + (value == null ? "null" : value.getClass().getSimpleName()) + "]");
                L.trackLogCode("w206");
                iterator.remove();
                continue;
            }

            if (value instanceof String) {
                value = truncateValueSize((String) value, limitsConfig.maxValueSize, L, tag);
            } else {
                value = withoutNonFiniteNumbers(value);
                if (!value.equals(entry.getValue())) {
                    L.w(tag + ": [UtilsSdkInternalLimits] truncateSegmentationKeysValues, removing NaN or infinity from the value, key:[" + entry.getKey() + "]");
                    L.trackLogCode("w206");
                }
            }
            if (!truncatedKey.equals(entry.getKey())) {
                iterator.remove(); // Removes the current entry from the original map
                gonnaReplace.put(truncatedKey, value); // Store the new entry to be replaced later
            } else if (!value.equals(entry.getValue())) {
                segmentation.put(truncatedKey, value); // Update value directly
            }
        }

        segmentation.putAll(gonnaReplace);
    }

    /**
     * Removes unsupported data types and applies following internal limits to the provided segmentation map:
     * - max key length
     * - max value size
     * - max number of keys
     *
     * @param segmentation Map<String, Object> @Nullable - segmentation map to apply limits to
     * @param limitsConfig ConfigSdkInternalLimits @NonNull - limits configuration
     * @param L ModuleLog @NonNull - logger
     * @param tag String @NonNull - tag to use in logs
     */
    protected static void applySdkInternalLimitsToSegmentation(@NonNull Map<String, Object> segmentation, @NonNull ConfigSdkInternalLimits limitsConfig, @NonNull ModuleLog L, @NonNull String tag) {
        assert limitsConfig != null;
        assert L != null;
        assert tag != null;
        assert segmentation != null;

        if (segmentation.isEmpty()) {
            L.d(tag + ": [UtilsSdkInternalLimits] applySdkInternalLimitsToSegmentation, map is empty, returning");
            return;
        }

        truncateSegmentationKeysValues(segmentation, limitsConfig, L, tag);
        truncateSegmentationValues(segmentation, limitsConfig.maxSegmentationValues, tag, L);
    }

    /**
     * Applies the following internal limits to the provided breadcrumbs:
     * - max value size
     * - max number of breadcrumbs
     *
     * @param breadcrumbs List<String> @NonNull - breadcrumbs to apply limits to
     * @param limitsConfig ConfigSdkInternalLimits @NonNull - limits configuration
     * @param L ModuleLog @NonNull - logger
     * @param tag String @NonNull - tag to use in logs
     */
    static void applyInternalLimitsToBreadcrumbs(@NonNull List<String> breadcrumbs, @NonNull ConfigSdkInternalLimits limitsConfig, @NonNull ModuleLog L, @NonNull String tag) {
        assert breadcrumbs != null;
        assert limitsConfig != null;
        assert L != null;
        assert tag != null;

        if (breadcrumbs.isEmpty()) {
            L.d(tag + ": [UtilsSdkInternalLimits] applyInternalLimitsToBreadcrumbs, breadcrumbs is empty, returning");
            return;
        }

        Iterator<String> iterator = breadcrumbs.iterator();
        while (iterator.hasNext()) {
            if (breadcrumbs.size() > limitsConfig.maxBreadcrumbCount) {
                String breadcrumb = iterator.next();
                L.d(tag + ": [UtilsSdkInternalLimits] applyInternalLimitsToBreadcrumbs, the breadcrumb buffer is full, dropping the oldest breadcrumb:[" + breadcrumb + "]");
                iterator.remove();
            } else {
                break;
            }
        }

        for (int i = 0; i < breadcrumbs.size(); i++) {
            String breadcrumb = breadcrumbs.get(i);
            String truncatedBreadcrumb = truncateValueSize(breadcrumb, limitsConfig.maxValueSize, L, tag);
            if (!truncatedBreadcrumb.equals(breadcrumb)) {
                breadcrumbs.set(i, truncatedBreadcrumb);
            }
        }
    }

    /**
     * Checks and transforms the provided Object if it does not
     * comply with the key count limit.
     *
     * @param maxCount Int @NonNull - max number of keys allowed
     * @param L ModuleLog @NonNull - Logger function
     * @param messagePrefix String @NonNull - name of the module this function was called
     * @param segmentation Map<String, Object> @Nullable- segmentation that will be checked
     */
    static <T> void truncateSegmentationValues(@NonNull final Map<String, T> segmentation, final int maxCount, @NonNull final String messagePrefix, final @NonNull ModuleLog L) {
        assert segmentation != null;
        assert maxCount >= 1;
        assert L != null;
        assert messagePrefix != null;

        if (segmentation.size() > maxCount) {
            L.trackLogCode("w203");
        }

        Iterator<Map.Entry<String, T>> iterator = segmentation.entrySet().iterator();
        while (iterator.hasNext()) {
            if (segmentation.size() > maxCount) {
                Map.Entry<String, T> value = iterator.next();
                String key = value.getKey();
                L.w(messagePrefix + ", Value exceeded the maximum segmentation count key:[" + key + "]");
                iterator.remove();
            } else {
                break;
            }
        }
    }

    /**
     * Used to remove reserved keys from segmentation map
     *
     * @param segmentation
     * @param reservedKeys
     * @param messagePrefix
     * @param L
     */
    static void removeReservedKeysFromSegmentation(@NonNull Map<String, Object> segmentation, @NonNull String[] reservedKeys, @NonNull String messagePrefix, @NonNull ModuleLog L) {
        assert segmentation != null;
        assert reservedKeys != null;
        assert L != null;
        assert messagePrefix != null;

        for (String rKey : reservedKeys) {
            if (segmentation.containsKey(rKey)) {
                L.w(messagePrefix + " provided segmentation contains protected key [" + rKey + "]");
                L.trackLogCode("w700");
                segmentation.remove(rKey);
            }
        }
    }

    /**
     * Removes unsupported data types
     *
     * @param data
     * @return returns true if any entry had been removed
     */
    static boolean removeUnsupportedDataTypes(@NonNull Map<String, Object> data, @NonNull ModuleLog L) {
        assert data != null;

        StringBuilder removedKeys = new StringBuilder(128);
        Map<String, Object> gonnaReplace = new ConcurrentHashMap<>();

        for (Iterator<Map.Entry<String, Object>> it = data.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Object> entry = it.next();
            String key = entry.getKey();
            Object value = entry.getValue();

            if (key == null || key.isEmpty() || !(isSupportedDataType(value))) {
                //found unsupported data type or null key or value, removing
                it.remove();
                L.trackLogCode(key == null || key.isEmpty() ? "w700" : "w206");
                removedKeys.append("key:[").append(key).append("] value:[").append(value).append("] type:[").append(value == null ? "null" : value.getClass().getSimpleName()).append("] ,");
            } else if (value instanceof List) {
                List<?> list = (List<?>) value;
                list = new ArrayList<>(list);
                int a = list.size();
                for (int i = 0; i < a; i++) {
                    Object element = list.get(i);
                    if (!isSupportedDataTypeBasic(element)) {
                        removedKeys.append("from_list").append(list).append("index:[").append(i).append("] value:[").append(element).append("] type:[").append(element == null ? "null" : element.getClass().getSimpleName()).append("] ,");
                        L.trackLogCode("w206");
                        list.remove(i);
                        i--;
                        a--;
                    }
                }
                gonnaReplace.put(key, list);
            } else if (value instanceof JSONArray) {
                JSONArray jsonArray = (JSONArray) value;
                int a = jsonArray.length();
                for (int i = 0; i < a; i++) {
                    Object element = jsonArray.opt(i);
                    if (!isSupportedDataTypeBasic(element)) {
                        removedKeys.append("from_list").append(jsonArray).append("index:[").append(i).append("] value:[").append(element).append("] type:[").append(element == null ? "null" : element.getClass().getSimpleName()).append("] ,");
                        L.trackLogCode("w206");
                        jsonArray.remove(i);
                        i--;
                        a--;
                    }
                }
                gonnaReplace.put(key, jsonArray);
            } else if (value.getClass().isArray()) {
                Object finiteValue = withoutNonFiniteNumbers(value);
                if (!finiteValue.equals(value)) {
                    removedKeys.append("from_array key:[").append(key).append("] NaN or infinity ,");
                    L.trackLogCode("w206");
                    gonnaReplace.put(key, finiteValue);
                }
            }
        }
        String removedKeysStr = removedKeys.toString();
        data.putAll(gonnaReplace);

        if (!removedKeysStr.isEmpty()) {
            L.w("[UtilsInternalLimits] removeUnsupportedDataTypes, removed " + removedKeysStr + " from the provided data map.");
        }

        return !removedKeysStr.isEmpty();
    }

    /**
     * Truncates the provided stack trace to the specified limit per line and returns the truncated stack trace.
     *
     * @param stackTrace the stack trace to truncate
     * @param maxStackTraceLineLength the maximum length of each line in the stack trace
     * @param tag the tag to use in logs
     * @param L the logger
     * @return the truncated stack trace
     */
    protected static String applyInternalLimitsToStackTraces(@NonNull String stackTrace, final int maxStackTraceLineLength, @NonNull String tag, @NonNull ModuleLog L) {
        assert stackTrace != null;
        assert maxStackTraceLineLength >= 1;
        assert tag != null;
        assert L != null;

        StringBuilder sb = new StringBuilder(stackTrace.length());
        boolean anyLineCut = false;

        String[] stackTraceLines = stackTrace.split("\n");
        for (int i = 0; i < stackTraceLines.length; i++) {
            String truncatedLine = UtilsInternalLimits.truncateString(stackTraceLines[i], maxStackTraceLineLength, L, tag, null);
            if (i != 0) {
                sb.append('\n');
            }
            sb.append(truncatedLine);
            anyLineCut |= truncatedLine.length() != stackTraceLines[i].length();
        }

        if (anyLineCut) {
            L.trackLogCode("w205");
        }

        return sb.toString();
    }

    private static boolean isSupportedDataTypeBasic(@Nullable Object value) {
        return (value instanceof String || value instanceof Integer || value instanceof Double || value instanceof Boolean || value instanceof Float || value instanceof Long) && !isNonFiniteNumber(value);
    }

    /**
     * @param value to check
     * @return true for NaN and infinity. They have no JSON form, and one of them makes the JSON text of everything around it null
     */
    static boolean isNonFiniteNumber(@Nullable Object value) {
        if (!(value instanceof Double || value instanceof Float)) {
            return false;
        }
        double number = ((Number) value).doubleValue();
        return Double.isNaN(number) || Double.isInfinite(number);
    }

    /**
     * Removes NaN and infinity from a list, a JSONArray or an array
     *
     * @param value any value of a supported data type
     * @return the value itself when it holds none of them, otherwise a list of its other elements
     */
    static @NonNull Object withoutNonFiniteNumbers(@NonNull Object value) {
        List<?> elements = elementsThatCanBeNonFinite(value);
        List<Object> finite = null;
        for (int i = 0; i < elements.size(); i++) {
            Object element = elements.get(i);
            if (isNonFiniteNumber(element)) {
                if (finite == null) {
                    finite = new ArrayList<>(elements.subList(0, i));
                }
            } else if (finite != null) {
                finite.add(element);
            }
        }
        return finite == null ? value : finite;
    }

    /**
     * @param value any value of a supported data type
     * @return the elements of a list, a JSONArray or an array that can hold NaN or infinity, as a view that copies
     * nothing, or an empty list for any other value
     */
    private static @NonNull List<?> elementsThatCanBeNonFinite(@NonNull final Object value) {
        if (value instanceof List) {
            return (List<?>) value;
        }
        if (value instanceof Object[]) {
            return Arrays.asList((Object[]) value);
        }
        if (value instanceof JSONArray) {
            final JSONArray array = (JSONArray) value;
            return new AbstractList<Object>() {
                @Override
                public Object get(int index) {
                    return array.opt(index);
                }

                @Override
                public int size() {
                    return array.length();
                }
            };
        }
        if (value instanceof double[]) {
            final double[] array = (double[]) value;
            return new AbstractList<Object>() {
                @Override
                public Object get(int index) {
                    return array[index];
                }

                @Override
                public int size() {
                    return array.length;
                }
            };
        }
        if (value instanceof float[]) {
            final float[] array = (float[]) value;
            return new AbstractList<Object>() {
                @Override
                public Object get(int index) {
                    return array[index];
                }

                @Override
                public int size() {
                    return array.length;
                }
            };
        }
        return Collections.emptyList();
    }

    /**
     * This function currently validates below segmentations:
     * - Event segmentations (custom ones not internal keys)
     * - Crash segmentations
     * - View segmentations
     * - User profile custom properties
     * - User profile custom properties modifiers
     * - Feedback widgets' results
     * This function also removes unsupported data types inside the collections
     *
     * @param value to check
     * @return true if the value is a supported data type
     */
    static boolean isSupportedDataType(@Nullable Object value) {
        if (isSupportedDataTypeBasic(value)) {
            return true;
        } else if (value instanceof List || value instanceof JSONArray) {
            return true;
        } else if (value != null && value.getClass().isArray()) {
            Class<?> componentType = value.getClass().getComponentType();
            return componentType == String.class || componentType == Integer.class || componentType == Double.class || componentType == Boolean.class || componentType == Float.class || componentType == Long.class
                || componentType == int.class || componentType == double.class || componentType == boolean.class || componentType == float.class || componentType == long.class;
        }
        return false;
    }
}
