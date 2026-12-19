package ly.count.android.sdk;

import android.os.AsyncTask;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Async task for making immediate server requests
 */
class ImmediateRequestMaker extends AsyncTask<Object, Void, JSONObject> implements ImmediateRequestI {

    /**
     * Used for callback from async task
     */
    protected interface InternalImmediateRequestCallback {
        void callback(JSONObject checkResponse);
    }

    InternalImmediateRequestCallback callback;
    ModuleLog L;
    // Set by the owning instance's ImmediateRequestGenerator so the executor choice follows the
    // instance that issued the request rather than Countly.sharedInstance().
    boolean useSerialExecutor = false;

    @Override
    public void doWork(@NonNull String requestData, @Nullable String customEndpoint, @NonNull ConnectionProcessor cp, boolean requestShouldBeDelayed, boolean networkingIsEnabled, @NonNull InternalImmediateRequestCallback callback, @NonNull ModuleLog log) {
        assert Utils.isNotNullOrEmpty(requestData);
        assert cp != null;
        assert log != null;
        assert callback != null;
        if (useSerialExecutor) {
            log.d("[ImmediateRequestMaker] Using serial executor");
            this.execute(requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log);
        } else {
            log.d("[ImmediateRequestMaker] Using parallel executor");
            this.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR, requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log);
        }
    }

    /**
     * Whether a request is the SDK behavior settings fetch, which always goes out so that the server can change the
     * settings back
     *
     * @param requestData the request
     * @return true for the fetch
     */
    static boolean isBehaviorSettingsFetch(@NonNull String requestData) {
        return requestData.contains("&method=sc&") || requestData.endsWith("&method=sc");
    }

    /**
     * params fields:
     * 0 - requestData
     * 1 - custom endpoint
     * 2 - connection processor
     * 3 - requestShouldBeDelayed
     * 4 - networkingIsEnabled
     * 5 - callback
     * 6 - log module
     */
    protected JSONObject doInBackground(Object... params) {
        final String requestData = (String) params[0];
        final String customEndpoint = (String) params[1];
        final ConnectionProcessor cp = (ConnectionProcessor) params[2];
        final boolean requestShouldBeDelayed = (boolean) params[3];
        final boolean networkingIsEnabled = (boolean) params[4];
        callback = (InternalImmediateRequestCallback) params[5];
        L = (ModuleLog) params[6];

        if (!networkingIsEnabled) {
            L.d("[ImmediateRequestMaker] ImmediateRequestMaker, Networking config is disabled, request cancelled. Endpoint[" + customEndpoint + "] request[" + requestData + "]");

            return null;
        }

        if (!isBehaviorSettingsFetch(requestData) && cp.requestInfoProvider_.ignoresAgentRequests()) {
            L.d("[ImmediateRequestMaker] ImmediateRequestMaker, software or an AI agent drives the app and agents are ignored, request cancelled. Endpoint[" + customEndpoint + "]");

            return null;
        }

        L.v("[ImmediateRequestMaker] Starting request");

        HttpURLConnection connection = null;
        BufferedReader reader = null;
        boolean wasSuccess = true;
        int previousSocketTag = UtilsNetworking.tagSocketsOfThread();

        try {
            L.d("[ImmediateRequestMaker] delayed[" + requestShouldBeDelayed + "] hasCallback[" + (callback != null) + "] endpoint[" + customEndpoint + "] request[" + requestData + "] url[" + cp.getServerURL() + "]");

            if (requestShouldBeDelayed) {
                //used in cases after something has to be done after a device id change
                L.v("[ImmediateRequestMaker] request should be delayed, waiting for 0.5 seconds");

                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    L.w("[ImmediateRequestMaker] While waiting for 0.5 seconds in ImmediateRequestMaker, sleep was interrupted");
                }
            }

            //getting connection ready
            try {
                connection = (HttpURLConnection) cp.urlConnectionForServerRequest(requestData, customEndpoint);
            } catch (IOException e) {
                L.d("[ImmediateRequestMaker] IOException while preparing the immediate request :[" + e.toString() + "]");

                return null;
            }

            //connecting
            connection.connect();

            InputStream stream;

            //todo check response code
            try {
                //assume there will be no error
                stream = connection.getInputStream();
            } catch (Exception ex) {
                //in case of exception, assume there was a error in the request
                //and change streams
                stream = connection.getErrorStream();
                wasSuccess = false;
            }

            if (stream == null) {
                L.d("[ImmediateRequestMaker] Encountered problem while making a immediate server request, received stream was null");
                return null;
            }

            //getting result
            reader = new BufferedReader(new InputStreamReader(stream));

            StringBuilder buffer = new StringBuilder();
            String line = "";

            while ((line = reader.readLine()) != null) {
                buffer.append(line).append("\n");
            }

            final String receivedBuffer = buffer.toString();

            if (wasSuccess) {
                L.d("[ImmediateRequestMaker] Received the following response, :[" + receivedBuffer + "]");

                // we check if the result was a json array or json object and convert the array into an object if necessary
                char firstChar = receivedBuffer.trim().charAt(0);
                if (firstChar == '[') {
                    return new JSONObject("{\"jsonArray\":" + receivedBuffer + "}");
                }
                return new JSONObject(receivedBuffer);
            } else {
                L.d("[ImmediateRequestMaker] Encountered problem while making a immediate server request, :[" + receivedBuffer + "]");
                cp.blockCompressionIfCompressed(connection);
                return null;
            }
        } catch (JSONException | StringIndexOutOfBoundsException e) {
            L.d("[ImmediateRequestMaker] Received an answer that is empty or not JSON while making a immediate server request, [" + e + "]");
            cp.blockCompressionIfCompressed(connection);
        } catch (Exception e) {
            L.d("[ImmediateRequestMaker] Received exception while making a immediate server request, [" + e + "]");
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
            try {
                if (reader != null) {
                    reader.close();
                }
            } catch (IOException e) {
                L.d("[ImmediateRequestMaker] Failed to close the response reader, [" + e + "]");
            }
            UtilsNetworking.restoreSocketTag(previousSocketTag);
        }
        L.v("[ImmediateRequestMaker] Finished request");
        return null;
    }

    @Override
    protected void onPostExecute(JSONObject result) {
        super.onPostExecute(result);
        L.v("[ImmediateRequestMaker] onPostExecute");

        if (callback != null) {
            callback.callback(result);
        }
    }
}
