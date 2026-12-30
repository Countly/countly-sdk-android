package ly.count.android.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import org.json.JSONObject;

class ModuleHealthCheck extends ModuleBase {

    ImmediateRequestGenerator immediateRequestGenerator;
    HealthCheckCounter hCounter;

    boolean healthCheckEnabled = true;

    boolean healthCheckSent = false;

    ModuleHealthCheck(@NonNull Countly cly, @NonNull CountlyConfig config) {
        super(cly, config);

        L.v("[ModuleHealthCheck] Initialising, enabled: " + healthCheckEnabled);
        hCounter = new HealthCheckCounter(config.storageProvider, L);
        config.healthTracker = hCounter;
        immediateRequestGenerator = config.immediateRequestGenerator;
        healthCheckEnabled = config.healthCheckEnabled;
    }

    /**
     * Hands the consent module to the module and its counters, so method usage and log codes of a feature are counted only
     * while that feature has consent.
     *
     * @param consentProvider the consent module of this instance
     */
    void setConsentProvider(@Nullable ConsentProvider consentProvider) {
        this.consentProvider = consentProvider;
        if (hCounter != null) {
            hCounter.consentProvider = consentProvider;
        }
    }

    @Override
    void initFinished(@NonNull final CountlyConfig config) {
        if (healthCheckEnabled) {
            sendHealthCheck();
        }
    }

    @Override
    void halt() {
        hCounter = null;
        immediateRequestGenerator = null;
    }

    @Override
    void onActivityStopped(int updatedActivityCount) {
        if (hCounter != null) {
            hCounter.saveState();
        }
    }

    /** @return true while the health check is disabled, or waits until the user decides about the consent */
    private boolean disabledOrWaiting() {
        if (!healthCheckEnabled) {
            L.d("[ModuleHealthCheck] sendHealthCheck, sending health info of the SDK to server is aborted, health check is disabled");
            return true;
        }
        if (consentProvider != null && consentProvider.isConsentUndecided()) {
            L.d("[ModuleHealthCheck] sendHealthCheck, sending health info of the SDK to server waits until the user decides about the consent");
            return true;
        }
        return false;
    }

    /**
     * Sends the health check once per initialization as an immediate request. It is skipped while disabled, while the user
     * is undecided about the consent (then sent with the decision), in temporary device ID mode (then sent when that mode
     * ends), while agents are ignored and software or an AI agent drives the app, and once sent. On an accepted answer
     * only the reported amounts are taken away from the counters. Logs at debug level only, as every warning and error is
     * counted by the health check.
     */
    void sendHealthCheck() {
        L.v("[ModuleHealthCheck] sendHealthCheck, attempting to send health information");

        if (disabledOrWaiting()) {
            return;
        }

        // this module is constructed before ModuleDeviceId, so its own deviceIdProvider is filled in by
        // the provider wiring block in Countly#init rather than by the ModuleBase constructor
        if (deviceIdProvider.isTemporaryIdEnabled()) {
            //temporary id mode enabled, abort
            L.d("[ModuleHealthCheck] sendHealthCheck, sending health info of the SDK to server is aborted, temporary device ID mode is set");
            return;
        }

        if (healthCheckSent) {
            L.d("[ModuleHealthCheck] sendHealthCheck, sending health info of the SDK to server is aborted, health check already sent");
            return;
        }

        final HealthCheckCounter counter = hCounter;
        if (counter == null) {
            L.d("[ModuleHealthCheck] sendHealthCheck, the SDK was halted, not sending a health check");
            return;
        }

        ModuleAgents agents = _cly.moduleAgents;
        if (agents != null && agents.ignoresRequests()) {
            L.d("[ModuleHealthCheck] sendHealthCheck, software or an AI agent drives the app and agents are ignored, the counters are kept for the next start");
            return;
        }

        healthCheckSent = true;

        String preparedMetrics = null;
        if (consentProvider == null || consentProvider.getConsent(Countly.CountlyFeatureNames.metrics)) {
            preparedMetrics = deviceInfo.getMetricsHealthCheck(_cly.context_, _cly.config_.metricOverride);
        }

        final JSONObject snapshot = counter.snapshot();
        StringBuilder requestData = new StringBuilder(requestQueueProvider.prepareHealthCheckRequest(preparedMetrics));
        ConnectionProcessor cp = requestQueueProvider.createConnectionProcessor();
        final boolean networkingIsEnabled = cp.configProvider_.getNetworkingEnabled();
        requestData.append(counter.createRequestParam(snapshot));

        immediateRequestGenerator.CreateImmediateRequestMaker().doWork(requestData.toString(), "/i", cp, false, networkingIsEnabled, checkResponse -> {
            if (checkResponse == null) {
                L.d("[ModuleHealthCheck] No response for sending health check, the counters are kept for the next start");
                return;
            }

            L.d("[ModuleHealthCheck] Retrieved request response: [" + checkResponse.toString() + "]");

            if (!checkResponse.has("result")) {
                L.d("[ModuleHealthCheck] Retrieved request response does not match expected pattern");
                return;
            }

            if (hCounter != counter) {
                L.d("[ModuleHealthCheck] sendHealthCheck, SDK was halted before the response returned, skipping counter reset");
                return;
            }

            L.d("[ModuleHealthCheck] sendHealthCheck, SDK health information sent successfully");
            counter.clearSentValues(snapshot);
        }, L);
    }
}
