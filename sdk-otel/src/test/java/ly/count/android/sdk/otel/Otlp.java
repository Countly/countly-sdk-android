package ly.count.android.sdk.otel;

import com.google.protobuf.Message;
import com.google.protobuf.util.JsonFormat;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Reads the module's request bodies with OpenTelemetry's own message classes. The parser refuses a field the protocol does
 * not have, so a wrong name fails the test.
 */
final class Otlp {

    /** Not used: every method is static. */
    private Otlp() {
    }

    /** Reads the body of a traces request. */
    static ExportTraceServiceRequest traces(byte[] body) throws Exception {
        return parse(body, ExportTraceServiceRequest.newBuilder()).build();
    }

    /** Reads the body of a metrics request. */
    static ExportMetricsServiceRequest metrics(byte[] body) throws Exception {
        return parse(body, ExportMetricsServiceRequest.newBuilder()).build();
    }

    /** Reads the body of a logs request. */
    static ExportLogsServiceRequest logs(byte[] body) throws Exception {
        return parse(body, ExportLogsServiceRequest.newBuilder()).build();
    }

    /** Attribute values as Java objects, by name. */
    static Map<String, Object> map(List<KeyValue> attributes) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (KeyValue attribute : attributes) {
            map.put(attribute.getKey(), value(attribute.getValue()));
        }
        return map;
    }

    /** The Java form of an attribute's value. */
    private static Object value(AnyValue value) {
        switch (value.getValueCase()) {
            case STRING_VALUE:
                return value.getStringValue();
            case BOOL_VALUE:
                return value.getBoolValue();
            case INT_VALUE:
                return value.getIntValue();
            case DOUBLE_VALUE:
                return value.getDoubleValue();
            case ARRAY_VALUE:
                List<Object> items = new ArrayList<>();
                for (AnyValue item : value.getArrayValue().getValuesList()) {
                    items.add(value(item));
                }
                return items;
            default:
                throw new AssertionError("unexpected value " + value);
        }
    }

    /** OTLP writes IDs as hexadecimal text where protobuf's JSON has base64, the only difference for these messages. */
    private static <B extends Message.Builder> B parse(byte[] body, B builder) throws Exception {
        JSONObject json = new JSONObject(new String(body, StandardCharsets.UTF_8));
        idsToBase64(json);
        JsonFormat.parser().merge(json.toString(), builder);
        return builder;
    }

    /** Replaces every ID below a node by its base64 form. */
    private static void idsToBase64(Object node) throws JSONException {
        if (node instanceof JSONArray) {
            for (int i = 0; i < ((JSONArray) node).length(); i++) {
                idsToBase64(((JSONArray) node).get(i));
            }
        } else if (node instanceof JSONObject) {
            JSONObject object = (JSONObject) node;
            List<String> keys = new ArrayList<>();
            object.keys().forEachRemaining(keys::add);
            for (String key : keys) {
                if (key.equals("traceId") || key.equals("spanId") || key.equals("parentSpanId")) {
                    object.put(key, Base64.getEncoder().encodeToString(bytes(object.getString(key))));
                } else {
                    idsToBase64(object.get(key));
                }
            }
        }
    }

    /** The bytes of a lowercase hexadecimal ID, and a failure for anything else. */
    private static byte[] bytes(String hex) {
        if (!hex.matches("([0-9a-f]{2})+")) {
            throw new AssertionError("not a lowercase hexadecimal ID: " + hex);
        }
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }

    /** An ID as lowercase hexadecimal text. */
    static String hex(com.google.protobuf.ByteString id) {
        StringBuilder hex = new StringBuilder();
        for (byte b : id.toByteArray()) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }
}
