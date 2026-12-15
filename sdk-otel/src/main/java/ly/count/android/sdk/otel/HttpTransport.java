package ly.count.android.sdk.otel;

import android.net.TrafficStats;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.zip.GZIPOutputStream;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import ly.count.android.sdk.otel.TransportResult.Kind;
import org.json.JSONException;
import org.json.JSONObject;

/** Sends OTLP/HTTP requests as gzipped JSON. Blocks, so it is called only on the module's own thread. */
final class HttpTransport implements OtlpTransport {

    private static final int TIMEOUT_MS = 30_000;
    private static final int MAX_ANSWER_BYTES = 64 * 1024;
    private static final int MAX_LOGGED_ANSWER = 256;
    private static final long MAX_RETRY_AFTER_MS = 10 * 60_000L;
    /** Names the module's sockets in network statistics. StrictMode reports sockets without a tag. */
    private static final int SOCKET_TAG = 0x434C5A;

    @NonNull private final String baseEndpoint;
    @NonNull private final Map<String, String> headers;
    @Nullable private final SSLSocketFactory sslSocketFactory;
    private final int timeoutMs;

    /**
     * @param baseEndpoint the address "/v1/&lt;signal&gt;" is added to
     * @param headers the headers of every request
     * @param sslSocketFactory makes the HTTPS sockets, or null for the platform's
     */
    HttpTransport(@NonNull String baseEndpoint, @NonNull Map<String, String> headers, @Nullable SSLSocketFactory sslSocketFactory) {
        this(baseEndpoint, headers, sslSocketFactory, TIMEOUT_MS);
    }

    /**
     * @param baseEndpoint the address "/v1/&lt;signal&gt;" is added to
     * @param headers the headers of every request
     * @param sslSocketFactory makes the HTTPS sockets, or null for the platform's
     * @param timeoutMs how long connecting, and each wait for the answer, may take
     */
    HttpTransport(@NonNull String baseEndpoint, @NonNull Map<String, String> headers, @Nullable SSLSocketFactory sslSocketFactory, int timeoutMs) {
        this.baseEndpoint = baseEndpoint;
        this.headers = headers;
        this.sslSocketFactory = sslSocketFactory;
        this.timeoutMs = timeoutMs;
    }

    @NonNull @Override public TransportResult send(@NonNull Signal signal, @NonNull byte[] body) {
        int previousTag = TrafficStats.getThreadStatsTag();
        TrafficStats.setThreadStatsTag(SOCKET_TAG);
        HttpURLConnection connection = null;
        boolean answered = false;
        try {
            connection = (HttpURLConnection) new URL(baseEndpoint + "/v1/" + signal.path).openConnection();
            if (sslSocketFactory != null && connection instanceof HttpsURLConnection) {
                ((HttpsURLConnection) connection).setSSLSocketFactory(sslSocketFactory);
            }
            connection.setConnectTimeout(timeoutMs);
            connection.setReadTimeout(timeoutMs);
            // a redirect would take the app key to an address the app did not configure
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            for (Map.Entry<String, String> header : headers.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Content-Encoding", "gzip");
            byte[] packed = gzip(body);
            connection.setFixedLengthStreamingMode(packed.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(packed);
            }
            int status = connection.getResponseCode();
            String answer = readAnswer(connection, status);
            answered = true;
            return resultOf(status, connection.getHeaderField("Retry-After"), answer);
        } catch (IOException e) {
            return new TransportResult(Kind.RETRY, 0, "no answer: " + e);
        } catch (RuntimeException e) {
            return new TransportResult(Kind.REJECTED, 0, "could not be sent: " + e);
        } finally {
            // an answered connection stays open for the next signal's request
            if (connection != null && !answered) {
                connection.disconnect();
            }
            TrafficStats.setThreadStatsTag(previousTag);
        }
    }

    /**
     * @param status the answer's HTTP status
     * @param retryAfter the answer's Retry-After header, or null
     * @param answer the start of the answer's body
     * @return what became of the request
     */
    @NonNull static TransportResult resultOf(int status, @Nullable String retryAfter, @NonNull String answer) {
        if (status >= 200 && status < 300) {
            return new TransportResult(Kind.ACCEPTED, 0, partialSuccessOf(answer));
        }
        if (status == 429 || status == 502 || status == 503 || status == 504) {
            return new TransportResult(Kind.RETRY, retryAfterMs(retryAfter, System.currentTimeMillis()), "HTTP " + status);
        }
        if (status >= 300 && status < 400) {
            return new TransportResult(Kind.REJECTED, 0, "HTTP " + status + ", redirects are not followed, check the address");
        }
        return new TransportResult(Kind.REJECTED, 0, "HTTP " + status + " " + answer.substring(0, Math.min(MAX_LOGGED_ANSWER, answer.length())));
    }

    /**
     * @param retryAfter a Retry-After header: seconds, or an HTTP date
     * @param nowMs the current time
     * @return how long it asks to wait, at most ten minutes, or 0 when it is missing or unreadable
     */
    static long retryAfterMs(@Nullable String retryAfter, long nowMs) {
        if (retryAfter == null) {
            return 0;
        }
        long waitMs;
        try {
            waitMs = (long) (Double.parseDouble(retryAfter.trim()) * 1000);
        } catch (NumberFormatException notSeconds) {
            SimpleDateFormat httpDate = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
            httpDate.setTimeZone(TimeZone.getTimeZone("GMT"));
            try {
                Date date = httpDate.parse(retryAfter.trim());
                waitMs = date == null ? 0 : date.getTime() - nowMs;
            } catch (ParseException notADate) {
                return 0;
            }
        }
        return Math.max(0, Math.min(MAX_RETRY_AFTER_MS, waitMs));
    }

    /**
     * @param answer the body of an accepted request's answer
     * @return what the server left out and why, or an empty text when it took everything
     */
    @NonNull private static String partialSuccessOf(@NonNull String answer) {
        if (!answer.contains("partialSuccess")) {
            return "";
        }
        try {
            JSONObject partial = new JSONObject(answer).optJSONObject("partialSuccess");
            if (partial == null) {
                return "";
            }
            long rejected = partial.optLong("rejectedSpans") + partial.optLong("rejectedDataPoints") + partial.optLong("rejectedLogRecords");
            String message = partial.optString("errorMessage");
            return rejected == 0 && message.isEmpty() ? "" : "the server left out " + rejected + " of them: " + message;
        } catch (JSONException e) {
            return "";
        }
    }

    /**
     * @param connection a connection that was answered
     * @param status the answer's HTTP status
     * @return the start of the answer's body, empty when there is none
     */
    @NonNull private static String readAnswer(@NonNull HttpURLConnection connection, int status) {
        try (InputStream in = status >= 400 ? connection.getErrorStream() : connection.getInputStream()) {
            if (in == null) {
                return "";
            }
            ByteArrayOutputStream answer = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while (answer.size() < MAX_ANSWER_BYTES && (read = in.read(buffer)) != -1) {
                answer.write(buffer, 0, read);
            }
            return answer.toString("UTF-8");
        } catch (IOException e) {
            // the status already decided what happens to the request
            return "";
        }
    }

    /**
     * @param body a request's body
     * @return it compressed
     * @throws IOException never, as it is written to memory
     */
    @NonNull private static byte[] gzip(@NonNull byte[] body) throws IOException {
        ByteArrayOutputStream packed = new ByteArrayOutputStream(body.length / 4 + 64);
        try (GZIPOutputStream gzip = new GZIPOutputStream(packed)) {
            gzip.write(body);
        }
        return packed.toByteArray();
    }
}
