/*
Copyright (c) 2012, 2013, 2014 Countly

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
*/
package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import ly.count.android.sdk.internal.RequestFile;
import ly.count.android.sdk.internal.ServerAnswer;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * ConnectionProcessor is a Runnable that is executed on a background
 * thread to submit session &amp; event data to a Count.ly server.
 *
 * NOTE: This class is only public to facilitate unit testing, because
 * of this bug in dexmaker: https://code.google.com/p/dexmaker/issues/detail?id=34
 */
public class ConnectionProcessor implements Runnable {
    private static final String CRLF = "\r\n";
    private static final String charset = "UTF-8";
    static final String REQUEST_COMPRESSION_MARKER = "content_encoding=gzip";
    private final StorageProvider storageProvider_;
    private final DeviceIdProvider deviceIdProvider_;
    final ConfigurationProvider configProvider_;

    HealthTracker healthTracker;

    final RequestInfoProvider requestInfoProvider_;
    private final String serverURL_;
    private final SSLSocketFactory sslSocketFactory_;

    private final Map<String, String> requestHeaderCustomValues_;
    private final Runnable backoffCallback_;
    private final Map<String, InternalRequestCallback> internalRequestCallbacks_;
    static String endPointOverrideTag = "&new_end_point=";

    ModuleLog L;

    public PerformanceCounterCollector pcc;

    /** Set when this processor has to stop, see {@link ConnectionQueue#claimStorage(String)}; checked before each request. */
    AtomicBoolean stopRequested;

    /** Set by the queue that builds this processor, so that each request goes to the server URL in use when it is sent. */
    BaseInfoProvider baseInfoProvider;

    ConnectionFactory connectionFactory = null;

    /** Set by the queue that builds this processor, so that a request it sends is removed as the queue holds it after a rewrite. */
    @Nullable ConnectionQueue queue;

    private enum RequestResult {
        OK,         // success
        RETRY,      // retry MAX_RETRIES_BEFORE_SLEEP before switching to SLEEP
        DROP        // the connection factory's transport refused the request for good
    }

    ConnectionProcessor(final String serverURL, final StorageProvider storageProvider, final DeviceIdProvider deviceIdProvider, final ConfigurationProvider configProvider,
        final RequestInfoProvider requestInfoProvider, final SSLSocketFactory sslSocketFactory, final Map<String, String> requestHeaderCustomValues, ModuleLog logModule,
        HealthTracker healthTracker, Runnable backoffCallback, final Map<String, InternalRequestCallback> internalRequestCallbacks) {
        serverURL_ = serverURL;
        storageProvider_ = storageProvider;
        deviceIdProvider_ = deviceIdProvider;
        configProvider_ = configProvider;
        sslSocketFactory_ = sslSocketFactory;
        requestHeaderCustomValues_ = requestHeaderCustomValues;
        requestInfoProvider_ = requestInfoProvider;
        backoffCallback_ = backoffCallback;
        internalRequestCallbacks_ = internalRequestCallbacks;
        L = logModule;
        this.healthTracker = healthTracker;
    }

    synchronized public @NonNull URLConnection urlConnectionForServerRequest(@NonNull String requestData, @Nullable final String customEndpoint) throws IOException {
        String urlEndpoint = "/i";
        if (customEndpoint != null) {
            urlEndpoint = customEndpoint;
        }
        // determine whether or not request has a binary image file, if it has request will be sent as POST request
        boolean hasPicturePath = requestData.contains(ModuleUserProfile.PICTURE_PATH_KEY);
        boolean usingHttpPost = requestData.contains("&crash=") || requestData.length() >= 2048 || requestInfoProvider_.isHttpPostForced() || hasPicturePath;

        long approximateDateSize = 0L;
        String urlStr = getServerURL() + urlEndpoint;
        String requestBody = requestData;

        if (usingHttpPost) {
            // for binary images, checksum will be calculated without url encoded value of the requestData
            // because they sent as form-data and server calculates it that way
            if (!hasPicturePath) {
                String checksum = UtilsNetworking.sha256Hash(requestData + requestInfoProvider_.getRequestSalt(), L);
                requestBody = requestData + "&checksum256=" + checksum;
                L.v("[ConnectionProcessor] The following checksum was added:[" + checksum + "]");
                approximateDateSize += requestBody.length(); // add request data to the estimated data size
            }
        } else {
            String checksum = UtilsNetworking.sha256Hash(requestData + requestInfoProvider_.getRequestSalt(), L);
            urlStr = urlStr + "?" + requestData + "&checksum256=" + checksum;
            L.v("[ConnectionProcessor] The following checksum was added:[" + checksum + "]");
        }

        byte[] compressedBody = new byte[0];
        if (usingHttpPost && !hasPicturePath && canCarryCompressionMarker(urlStr) && configProvider_.getRequestCompressionEnabled()) {
            compressedBody = UtilsNetworking.gzipRequestBody(requestBody, L);
            if (compressedBody.length > 0) {
                urlStr = urlStr.concat("?").concat(REQUEST_COMPRESSION_MARKER);
                approximateDateSize += compressedBody.length - requestBody.length();
                L.d("[ConnectionProcessor] The request body is sent gzip-compressed, [" + requestBody.length() + "] -> [" + compressedBody.length + "] bytes");
            }
        }
        approximateDateSize += urlStr.length();

        final URL url = new URL(urlStr);
        final HttpURLConnection conn;

        long pccTsOpenURLConnection = 0L;
        long pccTsConfigureConnection = 0L;
        long pccTsStartHeaderFieldSize = 0L;
        if (pcc != null) {
            pccTsOpenURLConnection = UtilsTime.getNanoTime();
        }

        final URLConnection urlConnection = openConnection(url);
        applySslSocketFactory(urlConnection);
        conn = (HttpURLConnection) urlConnection;

        if (pcc != null) {
            long openUrlConnectionTime = UtilsTime.getNanoTime() - pccTsOpenURLConnection;
            pcc.TrackCounterTimeNs("ConnectionProcessorUrlConnectionForServerRequest_01_OpenURLConnection", openUrlConnectionTime);
            pccTsConfigureConnection = UtilsTime.getNanoTime();
        }

        conn.setConnectTimeout(configProvider_.getRequestTimeoutDurationMillis());
        conn.setReadTimeout(configProvider_.getRequestTimeoutDurationMillis());
        conn.setUseCaches(false);
        conn.setDoInput(true);
        conn.setRequestMethod("GET");

        addCustomRequestHeaders(conn);

        L.v("[ConnectionProcessor] Has picturePath [" + hasPicturePath + "]");

        if (hasPicturePath) {
            approximateDateSize += writeMultipart(conn, requestData, null);
        } else {
            if (usingHttpPost) {
                conn.setDoOutput(true);
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");

                OutputStream os = conn.getOutputStream();
                if (compressedBody.length > 0) {
                    os.write(compressedBody);
                    os.flush();
                    os.close();
                } else {
                    BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(os, charset));
                    writer.write(requestBody);
                    writer.flush();
                    writer.close();
                    os.close();
                }
            } else {
                L.v("[ConnectionProcessor] Using HTTP GET");
                conn.setDoOutput(false);
            }
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("ConnectionProcessorUrlConnectionForServerRequest_02_ConfigureConnection", UtilsTime.getNanoTime() - pccTsConfigureConnection);
            pccTsStartHeaderFieldSize = UtilsTime.getNanoTime();
        }

        //calculating header field size
        try {
            //just after init, because of background operations, this might fail
            // HttpUrl::Builder of okhttp might give null pointer error because it may not be initialized yet
            int headerIndex = 0;

            while (true) {
                String key = conn.getHeaderFieldKey(headerIndex);
                if (key == null) {
                    break;
                }
                String value = conn.getHeaderField(headerIndex++);
                approximateDateSize += key.getBytes(StandardCharsets.US_ASCII).length + value.getBytes(StandardCharsets.US_ASCII).length + 2L;
            }
        } catch (Exception e) {
            L.e("[Connection Processor] urlConnectionForServerRequest, exception while calculating header field size: " + e);
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("ConnectionProcessorUrlConnectionForServerRequest_03_HeaderFieldSize", UtilsTime.getNanoTime() - pccTsStartHeaderFieldSize);
        }

        L.v("[ConnectionProcessor] Using HTTP POST: [" + usingHttpPost + "] forced:[" + requestInfoProvider_.isHttpPostForced()
            + "] length:[" + (requestData.length() >= 2048) + "] crash:[" + requestData.contains("&crash=") + "] | Approx data size: [" + approximateDateSize + " B]");
        return conn;
    }

    /**
     * Tells whether a request to the given URL can be sent compressed: the compression marker has to be the only query
     * of the URL, so a request whose URL already has a query is sent plain
     *
     * @param url the URL the request goes to, before the marker is added
     * @return true when the URL has no query
     */
    static boolean canCarryCompressionMarker(@NonNull String url) {
        return url.indexOf('?') == -1;
    }

    /**
     * Tells whether a connection made by {@link #urlConnectionForServerRequest} sends its body gzip-compressed
     *
     * @param conn the connection
     * @return true when its URL carries the compression marker as its query
     */
    static boolean isCompressedRequest(@Nullable URLConnection conn) {
        return conn != null && REQUEST_COMPRESSION_MARKER.equals(conn.getURL().getQuery());
    }

    /**
     * Stops request compression when the connection sent a compressed body; called after its answer was not accepted
     *
     * @param conn the connection whose answer was not accepted
     */
    void blockCompressionIfCompressed(@Nullable URLConnection conn) {
        if (isCompressedRequest(conn)) {
            configProvider_.blockRequestCompression();
        }
    }

    synchronized public @NonNull URLConnection urlConnectionForPreflightRequest(@NonNull String preflightData) throws IOException {
        long approxSize = preflightData.length();
        URL url = new URL(preflightData);

        long tOpen = pcc != null ? UtilsTime.getNanoTime() : 0;
        HttpURLConnection conn = (HttpURLConnection) openConnection(url);
        applySslSocketFactory(conn);

        if (pcc != null) {
            pcc.TrackCounterTimeNs("ConnectionProcessorUrlConnectionForPreflightRequest_01_OpenURLConnection", UtilsTime.getNanoTime() - tOpen);
            tOpen = UtilsTime.getNanoTime();
        }

        conn.setRequestMethod("HEAD");
        conn.setConnectTimeout(configProvider_.getRequestTimeoutDurationMillis());
        conn.setReadTimeout(configProvider_.getRequestTimeoutDurationMillis());
        conn.setUseCaches(false);
        conn.setDoInput(true);
        conn.setDoOutput(false);
        conn.setInstanceFollowRedirects(true);

        addCustomRequestHeaders(conn);

        if (pcc != null) {
            pcc.TrackCounterTimeNs("ConnectionProcessorUrlConnectionForPreflightRequest_02_ConfigureConnection", UtilsTime.getNanoTime() - tOpen);
            tOpen = UtilsTime.getNanoTime();
        }

        try {
            for (int i = 0; ; i++) {
                String key = conn.getHeaderFieldKey(i);
                if (key == null) {
                    break;
                }
                String value = conn.getHeaderField(i);
                approxSize += key.getBytes(StandardCharsets.US_ASCII).length + value.getBytes(StandardCharsets.US_ASCII).length + 2L;
            }
        } catch (Exception e) {
            L.e("[ConnectionProcessor] urlConnectionForPreflightRequest, exception while calculating header field size: " + e);
        }

        if (pcc != null) {
            pcc.TrackCounterTimeNs("ConnectionProcessorUrlConnectionForPreflightRequest_03_HeaderFieldSize", UtilsTime.getNanoTime() - tOpen);
        }

        L.v("[ConnectionProcessor] urlConnectionForPreflightRequest, Approx data size: [" + approxSize + " B]");
        return conn;
    }

    /**
     * Writes a request as a form: each parameter as a text field, the file a picture path names before that parameter,
     * then the checksum and the given file.
     *
     * @param conn the connection the form is written to
     * @param requestData the url encoded parameters
     * @param file the file that ends the form, or null for a request with a picture path. With a file there is a checksum
     * only when the SDK has a salt.
     * @return the approximate size of the form
     * @throws IOException if there is an error while writing the form
     */
    private long writeMultipart(@NonNull HttpURLConnection conn, @NonNull String requestData, @Nullable RequestFile file) throws IOException {
        String boundary = Long.toHexString(System.currentTimeMillis());// Just generate some unique random value as the boundary
        conn.setDoOutput(true);
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);// Line separator required by multipart/form-data.
        long approximateSize = 0;

        OutputStream output = conn.getOutputStream(); // setup streams for form-data writing
        PrintWriter writer = new PrintWriter(new OutputStreamWriter(output, charset), true);

        String[] params = requestData.split("&"); // split request data by key value pairs
        for (String key : params) {
            String[] kv = key.split("=", 2);
            approximateSize += 4 + boundary.length(); // 4 is the length of the static parts of the entry

            String param = kv[0];
            String value = UtilsNetworking.urlDecodeString(kv[1]);
            if (param.equals(ModuleUserProfile.PICTURE_PATH_KEY)) {
                approximateSize += addFileMultipart(output, writer, value, boundary);
            }

            approximateSize += addTextMultipart(writer, param, value, boundary);
        }

        String salt = requestInfoProvider_.getRequestSalt();
        if (file == null || Utils.isNotNullOrEmpty(salt)) {
            approximateSize += 4 + boundary.length(); // 4 is the length of the static parts of the entry
            approximateSize += addTextMultipart(writer, ModuleRequestQueue.CHECKSUM_256_KEY, UtilsNetworking.sha256Hash(UtilsNetworking.urlDecodeString(requestData) + salt, L), boundary);
        }
        if (file != null) {
            startFileMultipart(writer, file.field, file.name, file.contentType, boundary);
            output.write(file.content);
            output.flush();
            writer.append(CRLF).flush();
            approximateSize += file.content.length;
        }

        // End of multipart/form-data.
        writer.append("--").append(boundary).append("--").append(CRLF).flush();
        return approximateSize + 6 + boundary.length(); // 6 is the length of the static parts of the entry
    }

    /**
     * Return the size of the text multipart entry
     *
     * @param writer to write to
     * @param name of the entry
     * @param value of the entry
     * @return size of the entry
     */
    int addTextMultipart(PrintWriter writer, final String name, final String value, final String boundary) {
        writer.append("--").append(boundary).append(CRLF);
        writer.append("Content-Disposition: form-data; name=\"").append(name).append("\"").append(CRLF);
        writer.append(CRLF).append(value).append(CRLF).flush();
        return 49 + boundary.length() + name.length() + value.length(); // 45 is the length of the static parts of the entry
    }

    /**
     * Return the size of the file multipart entry
     *
     * @param output stream to write to
     * @param writer to write to
     * @param filePath of the file
     * @return size of the entry
     * @throws IOException if there is an error while reading the file
     */
    int addFileMultipart(OutputStream output, PrintWriter writer, final String filePath, final String boundary) throws IOException {
        if (Utils.isNullOrEmpty(filePath)) {
            return 0;
        }
        File file = new File(filePath);
        String contentType = URLConnection.guessContentTypeFromName(file.getName());
        int approximateDataSize = 0;

        startFileMultipart(writer, "file", file.getName(), contentType, boundary);
        try (FileInputStream fileInputStream = new FileInputStream(file)) {
            // write file to the buffer and stream
            byte[] buffer = new byte[1024];
            int len;
            try {
                while ((len = fileInputStream.read(buffer)) != -1) {
                    output.write(buffer, 0, len);
                    approximateDataSize += len;
                }
            } catch (IOException ex) {
                for (StackTraceElement e : ex.getStackTrace()) {
                    L.e("[ConnectionProcessor] addMultipart, error: " + e);
                }
            }
        }

        output.flush();
        writer.append(CRLF).flush();
        return 82 + boundary.length() + approximateDataSize + file.getName().length() + contentType.length(); // 78 is the length of the static parts of the entry
    }

    /**
     * Writes what comes before the content of a file in a form.
     *
     * @param writer to write to
     * @param field the name of the entry
     * @param fileName the name of the file
     * @param contentType what the file is
     * @param boundary what separates the entries
     */
    private static void startFileMultipart(PrintWriter writer, final String field, final String fileName, final String contentType, final String boundary) {
        writer.append("--").append(boundary).append(CRLF);
        writer.append("Content-Disposition: form-data; name=\"").append(field).append("\"; filename=\"").append(fileName).append("\"").append(CRLF);
        writer.append("Content-Type: ").append(contentType).append(CRLF);
        writer.append(CRLF).flush();
    }

    /**
     * Works through the stored request queue with the sockets of this thread tagged as the SDK's.
     */
    @Override
    public void run() {
        int previousSocketTag = UtilsNetworking.tagSocketsOfThread();
        try {
            processRequestQueue();
        } finally {
            if (queue != null) {
                queue.processorEnded();
            }
            UtilsNetworking.restoreSocketTag(previousSocketTag);
        }
    }

    /**
     * Works through the stored request queue, sending the requests in order.
     */
    private void processRequestQueue() {
        long wholeQueueStart = UtilsTime.getNanoTime();
        while (true) {
            L.setOwnTransportWork(false);
            long pccTsStartWholeQueue = 0L;
            long pccTsStartOnlyInternet = 0L;
            long pccTsStartTempIdCheck = 0L;
            long pccTsStartEndpointCheck = 0L;
            long pccTsStartOldRCheck = 0L;
            long pccTsStartGetURLConnection;
            long pccTsStartRemainingRequests = 0L;
            long pccTsReadingStream;
            long pccTsStartHandlingResponse;

            if (!configProvider_.getNetworkingEnabled()) {
                L.w("[ConnectionProcessor] run, Networking config is disabled, request queue skipped");
                break;
            }

            //------------------------
            // get stored requests
            final String[] storedRequests = queue != null ? queue.storedRequestsToSend() : storageProvider_.getRequests();

            //after the read, which may have waited for the answer to a request of an earlier queue
            if (stopRequested != null && stopRequested.get()) {
                L.d("[ConnectionProcessor] run, asked to stop, leaving the remaining requests to the queue that took over");
                break;
            }

            int storedRequestCount = storedRequests == null ? 0 : storedRequests.length;

            String msg = "[Connection Processor] Starting to run, there are [" + storedRequestCount + "] requests stored";
            if (storedRequestCount == 0) {
                L.v(msg);
            } else {
                L.i(msg);
            }

            if (storedRequests == null || storedRequestCount == 0) {
                L.i("[ConnectionProcessor] No requests in the queue, request queue skipped");
                // currently no data to send, we are done for now
                InternalRequestCallback globalCallback = internalRequestCallbacks_.get(ConnectionQueue.GLOBAL_RC_CALLBACK);
                if (globalCallback != null) {
                    globalCallback.onRQFinished();
                }
                break;
            }

            if (deviceIdProvider_.getDeviceId() == null) {
                // This might not be the case anymore, check it out TODO
                L.i("[ConnectionProcessor] No Device ID available yet, skipping request " + storedRequests[0]);
                break;
            }

            // get first request in a separate variable to modify and keep the original intact
            final String originalRequest = storedRequests[0];
            String requestData = originalRequest;//todo rework to another param approach

            //lines logged while sending a log batch are not gathered, or every tick would upload a batch about the last one
            L.setOwnTransportWork(originalRequest.contains("&" + ModuleLog.transportMarker));

            if (pcc != null) {
                pcc.TrackCounterTimeNs("ConnectionProcessorRun_01_GetRequest", UtilsTime.getNanoTime() - pccTsStartWholeQueue);
            }

            //------------------------

            if (pcc != null) {
                pccTsStartOldRCheck = UtilsTime.getNanoTime();
            }

            L.i("[ConnectionProcessor] Checking if the request is older than:[" + requestInfoProvider_.getRequestDropAgeHours() + "] hours");
            boolean isRequestOld = Utils.isRequestTooOld(requestData, requestInfoProvider_.getRequestDropAgeHours(), "[ConnectionProcessor]", L);

            if (pcc != null) {
                pcc.TrackCounterTimeNs("ConnectionProcessorRun_02_NetworkOldReq", UtilsTime.getNanoTime() - pccTsStartOldRCheck);
            }

            //------------------------

            if (pcc != null) {
                pccTsStartTempIdCheck = UtilsTime.getNanoTime();
            }
            // temp ID checks
            String temporaryIdTag = "&device_id=" + DeviceId.temporaryCountlyDeviceId;
            boolean containsTemporaryId = requestData.contains(temporaryIdTag);
            if (containsTemporaryId || deviceIdProvider_.isTemporaryIdEnabled()) {
                //we are about to change ID to the temporary one or
                //the internally set id is the temporary one

                //abort and wait for exiting temporary mode
                L.i("[ConnectionProcessor] Temporary ID detected, stalling requests. tmp id tag:[" + containsTemporaryId + "], temp ID set:[" + deviceIdProvider_.isTemporaryIdEnabled() + "]");
                break;
            }
            if (pcc != null) {
                pcc.TrackCounterTimeNs("ConnectionProcessorRun_03_NetworkTempID", UtilsTime.getNanoTime() - pccTsStartTempIdCheck);
            }

            //------------------------

            if (pcc != null) {
                pccTsStartEndpointCheck = UtilsTime.getNanoTime();
            }

            String customEndpoint = null;

            // checks if endPointOverrideTag exists in the eventData, and if so, extracts the endpoint and removes the tag from the evenData
            String[] extractionResult = Utils.extractValueFromString(requestData, endPointOverrideTag, "&");
            if (extractionResult[1] != null) {
                requestData = extractionResult[0];

                if (!extractionResult[1].isEmpty()) {
                    customEndpoint = extractionResult[1];
                }
                L.v("[ConnectionProcessor] Custom end point detected for the request:[" + customEndpoint + "]");
            }

            String[] callbackExtraction = Utils.extractValueFromString(requestData, "&callback_id=", "&");
            InternalRequestCallback requestCallback = null;
            String callbackID = callbackExtraction[1];
            if (callbackID != null) {
                requestData = callbackExtraction[0];
                requestCallback = internalRequestCallbacks_.get(callbackID);
                L.v("[ConnectionProcessor] run, Internal request callback detected for the request");
            }

            if (pcc != null) {
                pcc.TrackCounterTimeNs("ConnectionProcessorRun_04_NetworkCustomEndpoint", UtilsTime.getNanoTime() - pccTsStartEndpointCheck);
            }

            //------------------------

            if (pcc != null) {
                pccTsStartRemainingRequests = UtilsTime.getNanoTime();
            }

            // add the remaining request count
            requestData = requestData + "&rr=" + (storedRequestCount - 1);

            if (pcc != null) {
                pcc.TrackCounterTimeNs("ConnectionProcessorRun_06_remainingRequests", UtilsTime.getNanoTime() - pccTsStartRemainingRequests);
            }

            //------------------------

            if (!(requestInfoProvider_.isDeviceAppCrawler() && requestInfoProvider_.ifShouldIgnoreCrawlers()) && !isRequestOld) {
                //continue with sending the request to the server
                URLConnection conn = null;
                InputStream connInputStream = null;
                try {
                    pccTsStartGetURLConnection = UtilsTime.getNanoTime();

                    // initialize and open connection
                    conn = urlConnectionForServerRequest(requestData, customEndpoint);
                    long setupServerRequestTime = UtilsTime.getNanoTime() - pccTsStartGetURLConnection;
                    L.d("[ConnectionProcessor] run, TIMING Setup server request took:[" + setupServerRequestTime / 1_000_000.0d + "] ms");

                    if (pcc != null) {
                        pcc.TrackCounterTimeNs("ConnectionProcessorRun_07_SetupServerRequest", setupServerRequestTime);
                        pccTsStartOnlyInternet = UtilsTime.getNanoTime();
                    }
                    conn.connect();

                    if (pcc != null) {
                        pcc.TrackCounterTimeNs("ConnectionProcessorRun_08_NetworkOnlyInternet", UtilsTime.getNanoTime() - pccTsStartOnlyInternet);
                    }

                    pccTsStartHandlingResponse = UtilsTime.getNanoTime();
                    pccTsReadingStream = UtilsTime.getNanoTime();

                    int responseCode = 0;
                    String responseString = "";
                    String finalRefusal = null;
                    if (conn instanceof HttpURLConnection) {
                        final HttpURLConnection httpConn = (HttpURLConnection) conn;

                        try {
                            //assume there will be no error
                            connInputStream = httpConn.getInputStream();
                        } catch (Exception ex) {
                            //in case of exception, assume there was a error in the request and change streams
                            connInputStream = httpConn.getErrorStream();
                        }

                        responseCode = httpConn.getResponseCode();
                        responseString = Utils.inputStreamToString(connInputStream, L);
                        if (connectionFactory != null) {
                            finalRefusal = httpConn.getHeaderField(ConnectionFactory.FINAL_REFUSAL_HEADER);
                        }
                    }

                    long readingStreamTime = UtilsTime.getNanoTime() - pccTsReadingStream;
                    L.d("[Connection Processor] code:[" + responseCode + "], response:[" + responseString + "], response size:[" + responseString.length() + " B], request: " + requestData + ", url: " + getServerURL() + ", Reading stream took:[" + readingStreamTime / 1_000_000.0d + "] ms");

                    if (pcc != null) {
                        pcc.TrackCounterTimeNs("ConnectionProcessorRun_13_ReadingStream", readingStreamTime);
                    }

                    final RequestResult rRes;

                    if (responseCode >= 200 && responseCode < 300) {

                        if (responseString.isEmpty()) {
                            L.v("[ConnectionProcessor] Response was empty, will retry");
                            rRes = RequestResult.RETRY;
                        } else {
                            JSONObject jsonObject;
                            try {
                                jsonObject = new JSONObject(responseString);
                            } catch (JSONException ex) {
                                //failed to parse, so not a valid json
                                jsonObject = null;
                                L.d("[ConnectionProcessor] Failed to parse response [" + responseString + "].");
                            }

                            if (jsonObject == null) {
                                //received unparseable response, retrying
                                L.v("[ConnectionProcessor] Response was a unknown, will retry");
                                rRes = RequestResult.RETRY;
                            } else {
                                if (jsonObject.has("result")) {
                                    //contains result entry
                                    L.v("[ConnectionProcessor] Response was a success");
                                    rRes = RequestResult.OK;
                                } else {
                                    L.v("[ConnectionProcessor] Response does not contain 'result', will retry");
                                    rRes = RequestResult.RETRY;
                                }
                            }
                        }
                    } else if (responseCode >= 300 && responseCode < 400) {
                        //assume redirect
                        L.d("[ConnectionProcessor] Encountered redirect, will retry");
                        rRes = RequestResult.RETRY;
                    } else if (responseCode >= 400 && finalRefusal != null) {
                        L.w("[ConnectionProcessor] The request was refused for good by the connection factory's transport, it will be dropped instead of retried, reason:[" + finalRefusal + "]");
                        rRes = RequestResult.DROP;
                    } else if (responseCode == 400 || responseCode == 404) {
                        L.d("[ConnectionProcessor] Bad request, will still retry");
                        rRes = RequestResult.RETRY;
                    } else if (responseCode > 400) {
                        //server down, try again later
                        L.d("[ConnectionProcessor] Server is down, will retry");
                        rRes = RequestResult.RETRY;
                    } else {
                        L.d("[ConnectionProcessor] Bad response code, will retry");
                        rRes = RequestResult.RETRY;
                    }

                    // an 'if' needs to be used here so that a 'switch' statement does not 'eat' the 'break' call
                    // that is used to get out of the request loop
                    if (rRes == RequestResult.OK) {
                        if (requestCallback != null) {
                            requestCallback.onRequestCompleted(null, true);
                            internalRequestCallbacks_.remove(callbackID);
                        }
                        // successfully submitted event data to Count.ly server, so remove
                        // this one from the stored events collection
                        removeSentRequest(originalRequest);

                        if (configProvider_.getBOMEnabled() && backoff(setupServerRequestTime, storedRequestCount - 1, requestData)) {
                            backoffCallback_.run();
                            break;
                        }
                    } else if (rRes == RequestResult.DROP) {
                        if (requestCallback != null) {
                            requestCallback.onRequestCompleted(responseString, false);
                            internalRequestCallbacks_.remove(callbackID);
                        }
                        blockCompressionIfCompressed(conn);
                        healthTracker.logFailedNetworkRequest(responseCode, responseString);
                        healthTracker.saveState();
                        removeSentRequest(originalRequest);
                    } else {
                        if (requestCallback != null) {
                            requestCallback.onRequestCompleted(responseString, false);
                            internalRequestCallbacks_.remove(callbackID);
                        }
                        blockCompressionIfCompressed(conn);
                        // will retry later
                        // warning was logged above, stop processing, let next tick take care of retrying
                        healthTracker.logFailedNetworkRequest(responseCode, responseString);//notify the health tracker of the issue
                        healthTracker.saveState();

                        if (pcc != null) {
                            pcc.TrackCounterTimeNs("ConnectionProcessorRun_12_FailedRequest", UtilsTime.getNanoTime() - pccTsStartWholeQueue);
                        }

                        break;
                    }
                } catch (Exception e) {
                    L.d("[ConnectionProcessor] Got exception while trying to submit request data: [" + requestData + "] [" + e + "]");
                    if (requestCallback != null) {
                        requestCallback.onRequestCompleted(e.getMessage(), false);
                        internalRequestCallbacks_.remove(callbackID);
                    }
                    // if exception occurred, stop processing, let next tick take care of retrying
                    if (pcc != null) {
                        pcc.TrackCounterTimeNs("ConnectionProcessorRun_11_NetworkWholeQueueException", UtilsTime.getNanoTime() - pccTsStartWholeQueue);
                    }
                    break;
                } finally {
                    // free connection resources
                    if (conn instanceof HttpURLConnection) {
                        try {
                            if (connInputStream != null) {
                                connInputStream.close();
                            }
                        } catch (Throwable ignored) {
                        }

                        ((HttpURLConnection) conn).disconnect();
                    }
                }
                long handlingResponseTime = UtilsTime.getNanoTime() - pccTsStartHandlingResponse;
                L.d("[ConnectionProcessor] run, TIMING Handling response took:[" + handlingResponseTime / 1_000_000.0d + "] ms");
                if (pcc != null) {
                    pcc.TrackCounterTimeNs("ConnectionProcessorRun_09_HandlingResponse", handlingResponseTime);
                }
            } else {
                //device is identified as a app crawler and nothing is sent to the server
                if (isRequestOld) {
                    L.w("[ConnectionProcessor] request is too old, removing request " + originalRequest);
                    healthTracker.recordLogCode("w330");
                } else {
                    L.i("[ConnectionProcessor] Device identified as an app crawler, removing request " + originalRequest);
                }

                // Notify callback that request was dropped (not sent to server)
                if (requestCallback != null) {
                    String reason = isRequestOld ? "Request too old" : "Device is app crawler";
                    requestCallback.onRequestCompleted(reason, false);
                    internalRequestCallbacks_.remove(callbackID);
                }

                //remove stored data
                removeSentRequest(originalRequest);
            }

            if (pcc != null) {
                pcc.TrackCounterTimeNs("ConnectionProcessorRun_10_NetworkWholeQueue", UtilsTime.getNanoTime() - pccTsStartWholeQueue);
            }
        }
        L.setOwnTransportWork(false);
        long wholeQueueTime = UtilsTime.getNanoTime() - wholeQueueStart;
        L.v("[ConnectionProcessor] run, TIMING Whole queue took:[" + wholeQueueTime / 1_000_000.0d + "] ms");
    }

    /**
     * Removes a request this processor took from the queue, through the queue when there is one, which knows what a
     * rewrite since then made of it.
     *
     * @param originalRequest the request as it was taken from the queue
     */
    private void removeSentRequest(@NonNull String originalRequest) {
        if (queue != null) {
            queue.removeSentRequest();
        } else {
            storageProvider_.removeRequest(originalRequest);
        }
    }

    /**
     * Backoff mechanism to prevent flooding the server with requests when server is not able to respond
     * Needs 3 conditions to met:
     * - Request has a timestamp younger than 12 hrs
     * - The number of requests inside the queue is less than 10% of the max queue size
     * - The response time from the server is greater than or equal to ACCEPTED_TIMEOUT_SECONDS
     *
     * @param responseTimeMillis response time  in milliseconds
     * @param storedRequestCount number of requests in the queue
     * @param requestData request data
     * @return true if the backoff mechanism is triggered
     */
    private boolean backoff(long responseTimeMillis, int storedRequestCount, String requestData) {
        long responseTimeSeconds = responseTimeMillis / 1_000_000_000L;
        boolean result = false;

        // FLAG 1: a slow answer, FLAG 2: a queue that is not too full, FLAG 3: a request that is not too old
        if (responseTimeSeconds >= configProvider_.getBOMAcceptedTimeoutSeconds()
            && storedRequestCount <= storageProvider_.getMaxRequestQueueSize() * configProvider_.getBOMRQPercentage()
            && !Utils.isRequestTooOld(requestData, configProvider_.getBOMRequestAge(), "[ConnectionProcessor] backoff", L)) {
            result = true;
            healthTracker.logBackoffRequest();
        }

        if (!result) {
            healthTracker.logConsecutiveBackoffRequest();
        }

        return result;
    }

    /** The query string with the checksum of the tampering protection salt, or as it is when there is no salt. */
    @NonNull String signedQuery(@NonNull String query) {
        String salt = requestInfoProvider_.getRequestSalt();
        if (salt == null || salt.isEmpty()) {
            return query;
        }
        return query + "&" + ModuleRequestQueue.CHECKSUM_256_KEY + "=" + UtilsNetworking.sha256Hash(query + salt, L);
    }

    String getServerURL() {
        BaseInfoProvider provider = baseInfoProvider;
        return provider == null ? serverURL_ : provider.getServerURL();
    }

    /**
     * Opens the connection for one request, through the configured {@link ConnectionFactory} when there is one.
     *
     * @param url the full request URL
     * @return the connection to configure and send
     * @throws IOException if the connection cannot be created
     */
    private @NonNull URLConnection openConnection(@NonNull URL url) throws IOException {
        if (connectionFactory != null) {
            return connectionFactory.openConnection(url);
        }
        return url.openConnection();
    }

    /** Bare GET for a connection test probe: this instance's SSL factory and headers, no cache, redirects not followed. */
    synchronized @NonNull HttpURLConnection urlConnectionForProbe(@NonNull String url, int timeoutMs) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) openConnection(new URL(url));
        applySslSocketFactory(conn);

        conn.setRequestMethod("GET");
        conn.setInstanceFollowRedirects(false);
        conn.setUseCaches(false);
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setDoInput(true);
        conn.setDoOutput(false);

        addCustomRequestHeaders(conn);

        return conn;
    }

    /**
     * Opens a connection for a part of a recording, which the request queue does not carry, with the TLS settings, the
     * timeouts and the custom headers of the SDK's own requests
     */
    @NonNull HttpURLConnection urlConnectionForRecording(@NonNull URL url) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) openConnection(url);
        applySslSocketFactory(conn);

        conn.setConnectTimeout(configProvider_.getRequestTimeoutDurationMillis());
        conn.setReadTimeout(configProvider_.getRequestTimeoutDurationMillis());
        conn.setUseCaches(false);
        conn.setDoInput(true);

        addCustomRequestHeaders(conn);

        return conn;
    }

    /**
     * Sends a file with the parameters before it as a form, and waits for the answer. The connection is made and set up as
     * the one of every other request.
     *
     * @param requestData the url encoded parameters
     * @param endpoint the path on the server
     * @param file the file
     * @return the answer, with the status 0 when none came
     */
    @NonNull ServerAnswer sendFile(@NonNull String requestData, @NonNull String endpoint, @NonNull RequestFile file) {
        int previousSocketTag = UtilsNetworking.tagSocketsOfThread();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) openConnection(new URL(getServerURL() + endpoint));
            applySslSocketFactory(conn);
            conn.setConnectTimeout(configProvider_.getRequestTimeoutDurationMillis());
            conn.setReadTimeout(configProvider_.getRequestTimeoutDurationMillis());
            conn.setUseCaches(false);
            conn.setDoInput(true);
            addCustomRequestHeaders(conn);

            writeMultipart(conn, requestData, file);
            conn.connect();

            int status = conn.getResponseCode();
            try (InputStream answer = status >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
                String text = answer != null ? Utils.inputStreamToString(answer, L) : "";
                L.d("[ConnectionProcessor] sendFile, code:[" + status + "], response:[" + text + "], endpoint:[" + endpoint + "]");
                return new ServerAnswer(status, text);
            }
        } catch (IOException | RuntimeException e) {
            L.d("[ConnectionProcessor] sendFile, no answer came, endpoint:[" + endpoint + "], error:[" + e + "]");
            return new ServerAnswer(0, "");
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
            UtilsNetworking.restoreSocketTag(previousSocketTag);
        }
    }

    /**
     * Routes an HTTPS connection through this instance's SSL socket factory, the custom (FIPS) or the pinning one,
     * when it has one. A plain HTTP connection is left untouched.
     */
    private void applySslSocketFactory(@NonNull URLConnection connection) {
        if (sslSocketFactory_ != null && connection instanceof HttpsURLConnection) {
            ((HttpsURLConnection) connection).setSSLSocketFactory(sslSocketFactory_);
        }
    }

    /** Adds the custom request headers the developer configured, skipping entries without a name or a value. */
    private void addCustomRequestHeaders(@NonNull URLConnection connection) {
        if (requestHeaderCustomValues_ == null) {
            return;
        }

        L.v("[ConnectionProcessor] Adding [" + requestHeaderCustomValues_.size() + "] custom header fields");
        for (Map.Entry<String, String> entry : requestHeaderCustomValues_.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key != null && value != null && !key.isEmpty()) {
                connection.addRequestProperty(key, value);
            }
        }
    }

    // for unit testing
    StorageProvider getCountlyStore() {
        return storageProvider_;
    }
}
