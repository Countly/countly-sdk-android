package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import ly.count.android.sdk.ai.AiUsage;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Value rules of AI observability: names, endpoint kinds, token parts, cut text, previews and argument text. They follow the
 * rules of the other Countly SDKs, so that every SDK sends the same values for the same call.
 */
final class UtilsAi {
    static final String UNKNOWN = "unknown";
    static final String NOT_REPORTED = "not_reported";
    static final String TRUNCATION_MARKER = "\u2026";
    static final String NAME_COMMA = "\uff0c";

    private static final int MAX_LEVELS = 100;
    private static final int MAX_DIGITS = 100;
    private static final BigInteger TOO_LONG = BigInteger.TEN.pow(MAX_DIGITS);
    private static final Pattern JSON_WORD = Pattern.compile("true|false|null|-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?");

    private static final Map<String, String> FINISH_REASONS = new HashMap<>();
    private static final String[][] MODEL_VENDORS = {
        { "openai", "gpt-", "o1", "o3", "o4", "chatgpt", "davinci", "babbage", "text-embedding", "text-davinci" },
        { "anthropic", "claude" },
        { "google", "gemini", "palm", "text-bison" },
        { "cohere", "command", "cohere", "rerank" },
        { "mistral", "mistral", "mixtral", "magistral", "ministral", "codestral" },
        { "meta", "llama", "meta-llama" },
        { "deepseek", "deepseek" },
        { "xai", "grok" },
        { "alibaba", "qwen", "qwq" }
    };
    private static final Set<String> MODEL_ID_PREFIXES = new HashSet<>();
    private static final String[] REGIONS_WITH_OTHER_PRICES = { "jp.", "au.", "in.", "ca.", "us-gov." };
    private static final Set<String> VENDOR_HOSTS = new HashSet<>();
    private static final String[] VENDOR_SUFFIXES = { ".openai.com", ".anthropic.com", ".googleapis.com", ".cohere.com", ".cohere.ai", ".mistral.ai", ".deepseek.com", ".x.ai", ".groq.com" };
    private static final String[] AZURE_SUFFIXES = { ".openai.azure.com", ".cognitiveservices.azure.com", ".services.ai.azure.com" };
    private static final String[] LOCAL_SUFFIXES = { ".localhost", ".local", ".internal" };
    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
    private static final Pattern IPV6_UNIQUE_LOCAL = Pattern.compile("^f[cd][0-9a-f]{2}:");
    private static final Pattern IPV6_LINK_LOCAL = Pattern.compile("^fe[89ab][0-9a-f]:");
    private static final Pattern SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.\\-]*$");
    private static final Pattern VERSION_SUFFIX = Pattern.compile("-v\\d+:\\d+$");
    private static final Pattern TAG_SUFFIX = Pattern.compile(":\\d+$");
    private static final String[] INPUT_PARTS = { "cache_read", "cache_write", "input_audio", "input_image" };
    private static final String[] OUTPUT_PARTS = { "reasoning", "output_audio", "output_image" };

    static {
        String[][] reasons = {
            { "stop", "stop" }, { "end_turn", "stop" }, { "stop_sequence", "stop" }, { "complete", "stop" },
            { "length", "length" }, { "max_tokens", "length" },
            { "tool_calls", "tool_calls" }, { "tool_call", "tool_calls" }, { "tool_use", "tool_calls" }, { "function_call", "tool_calls" },
            { "content_filter", "content_filter" }, { "safety", "content_filter" }, { "recitation", "content_filter" },
            { "blocklist", "content_filter" }, { "prohibited_content", "content_filter" }, { "spii", "content_filter" },
            { "error", "error" }, { "malformed_function_call", "error" }
        };
        for (String[] reason : reasons) {
            FINISH_REASONS.put(reason[0], reason[1]);
        }
        String[] prefixes = {
            "openai", "azure", "azure_ai", "anthropic", "bedrock", "google", "gemini", "googleai", "google_vertexai", "vertex_ai", "vertexai", "models",
            "cohere", "mistral", "mistralai", "meta", "deepseek", "xai", "alibaba", "accounts", "us", "eu", "apac", "global"
        };
        for (String prefix : prefixes) {
            MODEL_ID_PREFIXES.add(prefix);
        }
        String[] hosts = {
            "api.openai.com", "api.anthropic.com", "generativelanguage.googleapis.com", "api.cohere.com", "api.cohere.ai", "api.mistral.ai",
            "api.deepseek.com", "api.x.ai", "api.groq.com", "api.perplexity.ai", "api.voyageai.com", "api.together.xyz", "api.fireworks.ai"
        };
        for (String host : hosts) {
            VENDOR_HOSTS.add(host);
        }
    }

    private UtilsAi() {
    }

    /**
     * A text after cutting, and whether it was cut.
     */
    static final class CutText {
        final @NonNull String text;
        final boolean truncated;

        /**
         * @param text the text
         * @param truncated true when the text was cut
         */
        CutText(@NonNull String text, boolean truncated) {
            this.text = text;
            this.truncated = truncated;
        }
    }

    /**
     * Token counts split into parts that never overlap: each part is cut to what the earlier ones left. A total that was not
     * reported is null, and its parts are left out.
     */
    static final class UsageSplit {
        final boolean reported;
        @Nullable Long input;
        @Nullable Long output;
        long fresh;
        long outputText;
        boolean clamped;
        final Map<String, Long> parts = new LinkedHashMap<>();

        /**
         * @param reported false when the model reported no usage
         */
        UsageSplit(boolean reported) {
            this.reported = reported;
        }

        /**
         * @param name part name, such as "cache_read"
         * @return the count of the part after the cut, 0 when it was not reported
         */
        long part(@NonNull String name) {
            Long value = parts.get(name);
            return value == null ? 0 : value;
        }

        /**
         * @return the usage fields of an interaction event, nothing when the model reported no usage
         */
        @NonNull Map<String, Object> asFields() {
            Map<String, Object> fields = new HashMap<>();
            if (!reported) {
                return fields;
            }
            if (input != null) {
                fields.put("usage_input", input);
                fields.put("usage_input_fresh", fresh);
            }
            if (output != null) {
                fields.put("usage_output", output);
                if (outputText != output) {
                    fields.put("usage_output_text", outputText);
                }
            }
            for (Map.Entry<String, Long> part : parts.entrySet()) {
                fields.put("usage_" + part.getKey(), part.getValue());
            }
            fields.put("usage_total", (input == null ? 0 : input) + (output == null ? 0 : output));
            return fields;
        }
    }

    /**
     * @param raw the finish reason the model reported
     * @return the normalized reason, and the model's own reason when it maps to "other" (else null)
     */
    static @NonNull String[] normalizeFinishReason(@Nullable String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new String[] { NOT_REPORTED, null };
        }
        String mapped = FINISH_REASONS.get(raw.trim().replace("-", "_").toLowerCase(Locale.ROOT));
        if (mapped != null) {
            return new String[] { mapped, null };
        }
        return new String[] { "other", raw };
    }

    /**
     * @param provider a provider ID
     * @return its lower case root, up to its first "." or "/", or null for no ID
     */
    static @Nullable String normalizeProvider(@Nullable String provider) {
        if (provider == null) {
            return null;
        }
        String root = provider.trim();
        int dot = root.indexOf('.');
        if (dot >= 0) {
            root = root.substring(0, dot);
        }
        int slash = root.indexOf('/');
        if (slash >= 0) {
            root = root.substring(0, slash);
        }
        root = root.toLowerCase(Locale.ROOT);
        return root.isEmpty() ? null : root;
    }

    /**
     * Reads a model ID without vendor and region prefixes or a version suffix, in lower case. Of an ARN only the part after its
     * last "/" is read. The Bedrock regions whose prices are higher keep their prefix, so that no price is found for them.
     *
     * @param model a model ID
     * @return the key to look the price up with
     */
    static @NonNull String normalizeModelKey(@NonNull String model) {
        String key = model.trim().toLowerCase(Locale.ROOT);
        int start = 0;
        while (true) {
            if (key.startsWith("arn:", start)) {
                start = Math.max(start, key.lastIndexOf('/') + 1);
            }
            int end = start;
            while (end < key.length() && key.charAt(end) != '.' && key.charAt(end) != '/') {
                end++;
            }
            if (end == key.length() || !MODEL_ID_PREFIXES.contains(key.substring(start, end))) {
                break;
            }
            start = end + 1;
        }
        key = VERSION_SUFFIX.matcher(key.substring(start)).replaceFirst("");
        return TAG_SUFFIX.matcher(key).replaceFirst("");
    }

    /**
     * @param model a model ID
     * @return the vendor that the start of the model name names, or null when it names none
     */
    static @Nullable String providerFromModel(@Nullable String model) {
        if (model == null || model.trim().isEmpty()) {
            return null;
        }
        String lower = model.trim().toLowerCase(Locale.ROOT);
        String vendor = vendorOf(lower.substring(lower.lastIndexOf('/') + 1));
        if (vendor != null) {
            return vendor;
        }
        String name = normalizeModelKey(model);
        for (String region : REGIONS_WITH_OTHER_PRICES) {
            if (name.startsWith(region)) {
                name = normalizeModelKey(name.substring(region.length()));
                break;
            }
        }
        return vendorOf(name);
    }

    /**
     * @param baseUrl the base URL a call went to
     * @return the kind of the endpoint and its host name (null when there is none)
     */
    static @NonNull String[] classifyApiHost(@Nullable String baseUrl) {
        String host = baseUrl == null ? null : hostOf(baseUrl);
        if (host == null) {
            return new String[] { UNKNOWN, null };
        }
        if (isLocal(host)) {
            return new String[] { "local_infra", host };
        }
        if (endsWithAny(host, AZURE_SUFFIXES)) {
            return new String[] { "azure_openai", host };
        }
        if (isVendor(host)) {
            return new String[] { "vendor_direct", host };
        }
        return new String[] { "gateway", host };
    }

    /**
     * Cuts a text to at most cap characters, the marker included. Characters are counted as code points, so a character made
     * of two code units is never split.
     *
     * @param text the text
     * @param cap the most characters to keep, at least 1
     * @return the text, cut when it was longer
     */
    static @NonNull CutText cutText(@NonNull String text, int cap) {
        int length = text.codePointCount(0, text.length());
        if (length <= cap) {
            return new CutText(text, false);
        }
        if (cap <= 1) {
            return new CutText(cap == 1 ? TRUNCATION_MARKER : "", true);
        }
        return new CutText(text.substring(0, text.offsetByCodePoints(0, cap - 1)) + TRUNCATION_MARKER, true);
    }

    /**
     * @param text a text
     * @return its length in characters (code points)
     */
    static int length(@NonNull String text) {
        return text.codePointCount(0, text.length());
    }

    /**
     * @param value a prompt or an answer
     * @param cap the most characters to keep
     * @return its preview, a JSON object or array trimmed, or null when there is no text
     */
    static @Nullable CutText preview(@Nullable String value, int cap) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        String trimmed = value.trim();
        return cutText(isJsonContainer(trimmed) ? trimmed : value, cap);
    }

    /**
     * @param value a tool argument value
     * @return the value as text: a string as it is, any other value as JSON, null when JSON can not hold it
     */
    static @Nullable String paramText(@Nullable Object value) {
        if (value instanceof String) {
            return (String) value;
        }
        if (value == null) {
            return "null";
        }
        Object json = jsonValue(value);
        if (json == null) {
            return null;
        }
        String text = json instanceof Number ? numberText((Number) json) : json.toString();
        // org.json writes "/" as "\/"; both are the same JSON, the plain form reads better in the dashboard
        return text == null ? null : text.replace("\\/", "/");
    }

    /**
     * Copies a value of the app into the types of org.json, so that a later change by the app does not reach it.
     *
     * @param value a value of the app
     * @return a string, number, boolean, JSONObject, JSONArray or JSONObject.NULL, or null when JSON can not hold the value: a
     * number that is not finite or has more than 100 digits, more than 100 levels, a container that holds itself or throws while
     * it is read, or any other type
     */
    static @Nullable Object jsonValue(@Nullable Object value) {
        try {
            return jsonValue(value, new IdentityHashMap<>());
        } catch (JSONException | RuntimeException e) {
            return null;
        }
    }

    /**
     * @param value a value of the app
     * @param open the containers the value is in
     * @return the copy of the value
     * @throws JSONException when JSON can not hold the value
     */
    private static @NonNull Object jsonValue(@Nullable Object value, @NonNull Map<Object, Boolean> open) throws JSONException {
        if (value == null || value == JSONObject.NULL) {
            return JSONObject.NULL;
        }
        if (value instanceof String || value instanceof Boolean || isJsonNumber(value)) {
            return value;
        }
        if (open.size() == MAX_LEVELS || open.put(value, Boolean.TRUE) != null) {
            throw new JSONException("too many levels");
        }
        Object copy;
        if (value instanceof Map) {
            JSONObject object = new JSONObject();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                object.put(String.valueOf(entry.getKey()), jsonValue(entry.getValue(), open));
            }
            copy = object;
        } else if (value instanceof JSONObject) {
            JSONObject object = new JSONObject();
            for (Iterator<String> names = ((JSONObject) value).keys(); names.hasNext(); ) {
                String name = names.next();
                object.put(name, jsonValue(((JSONObject) value).opt(name), open));
            }
            copy = object;
        } else {
            copy = jsonArray(value, open);
        }
        open.remove(value);
        return copy;
    }

    /**
     * @param list a collection, an array or a JSONArray
     * @param open the containers the items are in
     * @return the copy of the list
     * @throws JSONException when JSON can not hold the value
     */
    private static @NonNull JSONArray jsonArray(@NonNull Object list, @NonNull Map<Object, Boolean> open) throws JSONException {
        JSONArray copy = new JSONArray();
        if (list instanceof Collection) {
            for (Object item : (Collection<?>) list) {
                copy.put(jsonValue(item, open));
            }
        } else if (list instanceof JSONArray) {
            for (int i = 0; i < ((JSONArray) list).length(); i++) {
                copy.put(jsonValue(((JSONArray) list).opt(i), open));
            }
        } else if (list.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(list); i++) {
                copy.put(jsonValue(Array.get(list, i), open));
            }
        } else {
            throw new JSONException("no type of JSON");
        }
        return copy;
    }

    /**
     * @param value a value from {@link #jsonValue(Object)}
     * @return how many values it is made of, itself and nested ones included, so 1 for a value that holds no others
     */
    static int countOfValues(@Nullable Object value) {
        int count = 1;
        if (value instanceof JSONArray) {
            for (int i = 0; i < ((JSONArray) value).length(); i++) {
                count += countOfValues(((JSONArray) value).opt(i));
            }
        } else if (value instanceof JSONObject) {
            for (Iterator<String> names = ((JSONObject) value).keys(); names.hasNext(); ) {
                count += countOfValues(((JSONObject) value).opt(names.next()));
            }
        }
        return count;
    }

    /**
     * @param value a value of the app
     * @return true for a finite number of at most 100 digits
     */
    private static boolean isJsonNumber(@NonNull Object value) {
        if (value instanceof BigInteger || value instanceof BigDecimal) {
            BigInteger digits = value instanceof BigDecimal ? ((BigDecimal) value).unscaledValue() : (BigInteger) value;
            return digits.abs().compareTo(TOO_LONG) < 0 && !Double.isInfinite(((Number) value).doubleValue());
        }
        if (value instanceof Double || value instanceof Float) {
            double number = ((Number) value).doubleValue();
            return !Double.isNaN(number) && !Double.isInfinite(number);
        }
        return value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte;
    }

    /**
     * @param names names, in their order
     * @return the names joined with commas, a comma inside a name replaced, because the server splits at commas
     */
    static @NonNull String joinNames(@NonNull Iterable<String> names) {
        StringBuilder joined = new StringBuilder();
        for (String name : names) {
            if (joined.length() > 0) {
                joined.append(',');
            }
            joined.append(name.replace(",", NAME_COMMA));
        }
        return joined.toString();
    }

    /**
     * Splits reported token counts into parts that never add up to more than their total. When only one total was reported,
     * the parts of the other one are left out. A count below 0 must be removed before.
     *
     * @param usage token counts, or null for none
     * @return the split counts
     */
    static @NonNull UsageSplit splitUsage(@Nullable AiUsage usage) {
        if (usage == null || (usage.getInput() == null && usage.getOutput() == null)) {
            return new UsageSplit(false);
        }
        UsageSplit split = new UsageSplit(true);
        if (usage.getInput() != null) {
            long input = usage.getInput();
            Integer[] parts = { usage.getCacheRead(), usage.getCacheWrite(), usage.getInputAudio(), usage.getInputImage() };
            split.clamped = take(split, input, INPUT_PARTS, parts) > input;
            split.input = input;
            split.fresh = input - sum(split, INPUT_PARTS);
        }
        if (usage.getOutput() != null) {
            long output = usage.getOutput();
            Integer[] parts = { usage.getReasoning(), usage.getOutputAudio(), usage.getOutputImage() };
            split.clamped |= take(split, output, OUTPUT_PARTS, parts) > output;
            split.output = output;
            split.outputText = output - sum(split, OUTPUT_PARTS);
        }
        return split;
    }

    /**
     * @param split where the parts go
     * @param total the total the parts belong to
     * @param names part names
     * @param values part counts, null when not reported
     * @return the sum of the reported counts before the cut
     */
    private static long take(@NonNull UsageSplit split, long total, @NonNull String[] names, @NonNull Integer[] values) {
        long left = total;
        long claimed = 0;
        for (int i = 0; i < names.length; i++) {
            if (values[i] == null) {
                continue;
            }
            claimed += values[i];
            long part = Math.min(values[i], left);
            split.parts.put(names[i], part);
            left -= part;
        }
        return claimed;
    }

    /**
     * @param split the split counts
     * @param names part names
     * @return the sum of the parts after the cut
     */
    private static long sum(@NonNull UsageSplit split, @NonNull String[] names) {
        long total = 0;
        for (String name : names) {
            total += split.part(name);
        }
        return total;
    }

    /**
     * @param name a model name in lower case
     * @return the vendor whose name prefix it starts with, or null
     */
    private static @Nullable String vendorOf(@NonNull String name) {
        for (String[] vendor : MODEL_VENDORS) {
            for (int i = 1; i < vendor.length; i++) {
                if (name.startsWith(vendor[i])) {
                    return vendor[0];
                }
            }
        }
        return null;
    }

    /**
     * Reads the host name of a base URL the way a URL parser does, also when the URL has no scheme.
     *
     * @param baseUrl the base URL
     * @return the host name in lower case, or null when there is none or the URL is broken
     */
    private static @Nullable String hostOf(@NonNull String baseUrl) {
        String raw = baseUrl.trim();
        if (raw.isEmpty()) {
            return null;
        }
        try {
            String host = netlocHost(raw);
            if (host == null) {
                int start = 0;
                while (start < raw.length() && raw.charAt(start) == '/') {
                    start++;
                }
                host = netlocHost("http://" + raw.substring(start));
            }
            return host;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * @param url a URL
     * @return the host of its authority in lower case, or null when it has none
     * @throws IllegalArgumentException when the authority has an unclosed IPv6 bracket
     */
    private static @Nullable String netlocHost(@NonNull String url) {
        String rest = url;
        int colon = url.indexOf(':');
        if (colon > 0 && SCHEME.matcher(url.substring(0, colon)).matches()) {
            rest = url.substring(colon + 1);
        }
        if (!rest.startsWith("//")) {
            return null;
        }
        rest = rest.substring(2);
        int end = rest.length();
        for (char stop : new char[] { '/', '?', '#' }) {
            int index = rest.indexOf(stop);
            if (index >= 0 && index < end) {
                end = index;
            }
        }
        String netloc = rest.substring(0, end);
        if (netloc.contains("[") != netloc.contains("]")) {
            throw new IllegalArgumentException("invalid IPv6 URL");
        }
        String hostPort = netloc.substring(netloc.lastIndexOf('@') + 1);
        String host;
        if (hostPort.startsWith("[")) {
            int close = hostPort.indexOf(']');
            host = close > 0 ? hostPort.substring(1, close) : "";
        } else {
            int port = hostPort.indexOf(':');
            host = port >= 0 ? hostPort.substring(0, port) : hostPort;
        }
        return host.isEmpty() ? null : host.toLowerCase(Locale.ROOT);
    }

    /**
     * @param host a host name in lower case
     * @return true for a loopback, private network or link local address and the local name suffixes
     */
    private static boolean isLocal(@NonNull String host) {
        if ("localhost".equals(host) || endsWithAny(host, LOCAL_SUFFIXES)) {
            return true;
        }
        if ("0.0.0.0".equals(host) || "::".equals(host) || "::1".equals(host) || "0:0:0:0:0:0:0:1".equals(host)) {
            return true;
        }
        Matcher v4 = IPV4.matcher(host);
        if (v4.matches()) {
            int a = Integer.parseInt(v4.group(1));
            int b = Integer.parseInt(v4.group(2));
            return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b >= 16 && b <= 31) || (a == 169 && b == 254);
        }
        return IPV6_UNIQUE_LOCAL.matcher(host).find() || IPV6_LINK_LOCAL.matcher(host).find();
    }

    /**
     * @param host a host name in lower case
     * @return true for a host of a model vendor
     */
    private static boolean isVendor(@NonNull String host) {
        if (VENDOR_HOSTS.contains(host)) {
            return true;
        }
        if (host.endsWith(".amazonaws.com")) {
            return host.startsWith("bedrock") || host.contains(".sagemaker.");
        }
        return endsWithAny(host, VENDOR_SUFFIXES);
    }

    /**
     * @param value a text
     * @param suffixes suffixes
     * @return true when the text ends with one of them
     */
    private static boolean endsWithAny(@NonNull String value, @NonNull String[] suffixes) {
        for (String suffix : suffixes) {
            if (value.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param text a trimmed text
     * @return true when the whole text is one JSON object or array of at most 100 levels, with numbers of at most 100 digits
     */
    private static boolean isJsonContainer(@NonNull String text) {
        if (!(text.startsWith("{") || text.startsWith("[")) || !isSafeToParse(text)) {
            return false;
        }
        try {
            JSONTokener tokener = new JSONTokener(text);
            Object value = tokener.nextValue();
            return (value instanceof JSONObject || value instanceof JSONArray) && !tokener.more();
        } catch (JSONException e) {
            return false;
        }
    }

    /**
     * Checks a text that a user or a model may have written before org.json parses it: a deeply nested one exhausts the stack
     * there. What org.json reads beyond JSON (other quotes, comments, bare words) is refused too, because it could hide levels.
     *
     * @param text any text
     * @return false when the text is not JSON, has more than 100 levels or a number of more than 100 digits
     */
    private static boolean isSafeToParse(@NonNull String text) {
        int levels = 0;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '"') {
                for (i++; i < text.length() && text.charAt(i) != '"'; i++) {
                    if (text.charAt(i) == '\\') {
                        i++;
                    }
                }
                i++;
            } else if (" \t\r\n,:[]{}".indexOf(c) >= 0) {
                levels += c == '[' || c == '{' ? 1 : c == ']' || c == '}' ? -1 : 0;
                if (levels > MAX_LEVELS) {
                    return false;
                }
                i++;
            } else {
                int start = i;
                int digits = 0;
                while (i < text.length() && " \t\r\n,:[]{}\"".indexOf(text.charAt(i)) < 0) {
                    digits += text.charAt(i) >= '0' && text.charAt(i) <= '9' ? 1 : 0;
                    i++;
                }
                if (digits > MAX_DIGITS || i - start > MAX_DIGITS + 5 || !JSON_WORD.matcher(text.substring(start, i)).matches()) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * @param number a finite number
     * @return the number as JSON writes it
     */
    private static @Nullable String numberText(@NonNull Number number) {
        try {
            return JSONObject.numberToString(number);
        } catch (JSONException e) {
            return null;
        }
    }
}
