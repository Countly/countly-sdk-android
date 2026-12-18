package ly.count.android.sdk.otel;

import android.app.Application;
import java.util.Collections;
import org.junit.Rule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class CountlyOtelConfigTest {

    @Rule public final Harness harness = new Harness();

    @Test public void defaults() {
        CountlyOtelConfig config = Harness.config();

        assertNull(config.startProblem());
        assertEquals("https://countly.example/v2", config.baseEndpoint());
        assertEquals(Collections.singletonMap("X-Countly-App-Key", "app-key"), config.requestHeaders());
        assertTrue(config.enabled);
        assertEquals(1.0, config.sampleRate, 0);
        assertEquals(3000, config.keepSlowerThanMillis);
        assertEquals(2048, config.maxQueueSize);
        assertEquals(512, config.maxBatchSize);
        assertEquals(5000, config.scheduledDelayMillis);
        assertEquals(128, config.attributeCountLimit);
        assertEquals(1024, config.attributeValueLengthLimit);
        assertFalse(config.autoInstrument);
        assertTrue(config.instrumentScreens);
        assertTrue(config.captureErrors);
        assertTrue(config.deviceMetrics);
        assertTrue(config.tracePropagationTargets.isEmpty());
        assertNull(config.serviceName);
        assertNull(config.sslSocketFactory);
        assertTrue(harness.log().isEmpty());
    }

    @Test public void validValuesAreKept() {
        CountlyOtelConfig config = Harness.config().setSampleRate(0).setKeepSlowerThanMillis(6).setMaxQueueSize(1).setMaxBatchSize(2).setScheduledDelayMillis(3)
            .setAttributeCountLimit(4).setAttributeValueLengthLimit(5).setServiceName("shop").setEnabled(false).setAutoInstrument(true)
            .setInstrumentScreens(false).setCaptureErrors(false).setDeviceMetrics(false).addTracePropagationTarget("API.Example.com")
            .addResourceAttribute("deployment.environment.name", "staging").addHeader("X-Tenant", "a b");

        assertEquals(0.0, config.sampleRate, 0);
        assertEquals(6, config.keepSlowerThanMillis);
        assertEquals(1.0, Harness.config().setSampleRate(0.5).setSampleRate(1).sampleRate, 0);
        assertEquals(1, config.maxQueueSize);
        assertEquals(2, config.maxBatchSize);
        assertEquals(3, config.scheduledDelayMillis);
        assertEquals(4, config.attributeCountLimit);
        assertEquals(5, config.attributeValueLengthLimit);
        assertEquals("shop", config.serviceName);
        assertFalse(config.enabled);
        assertTrue(config.autoInstrument);
        assertFalse(config.instrumentScreens);
        assertFalse(config.captureErrors);
        assertFalse(config.deviceMetrics);
        assertEquals(Collections.singletonList("api.example.com"), config.tracePropagationTargets);
        assertEquals(Collections.singletonMap("deployment.environment.name", "staging"), config.resourceAttributes);
        assertEquals("a b", config.requestHeaders().get("X-Tenant"));
        assertTrue(harness.log().isEmpty());
    }

    @Test public void invalidValuesAreIgnoredWithAWarning() {
        CountlyOtelConfig config = Harness.config().setSampleRate(0.25);

        config.setSampleRate(-0.1).setSampleRate(1.1).setSampleRate(Double.NaN);
        assertEquals(0.25, config.sampleRate, 0);
        assertEquals(3, harness.warnings("setSampleRate").size());

        config.setKeepSlowerThanMillis(0).setKeepSlowerThanMillis(-1);
        assertEquals(3000, config.keepSlowerThanMillis);
        assertEquals(2, harness.warnings("setKeepSlowerThanMillis").size());

        config.setMaxQueueSize(0).setMaxBatchSize(-1).setScheduledDelayMillis(0).setAttributeCountLimit(0).setAttributeValueLengthLimit(-5);
        assertEquals(2048, config.maxQueueSize);
        assertEquals(512, config.maxBatchSize);
        assertEquals(5000, config.scheduledDelayMillis);
        assertEquals(128, config.attributeCountLimit);
        assertEquals(1024, config.attributeValueLengthLimit);
        assertEquals("two of setKeepSlowerThanMillis, five of the others", 7, harness.warnings("is not above 0").size());

        config.setServiceName(null).setServiceName(" ");
        assertNull(config.serviceName);
        assertEquals(2, harness.warnings("setServiceName").size());

        config.addResourceAttribute(null, "v").addResourceAttribute("", "v").addResourceAttribute("k", null)
            .addResourceAttribute("device.id", "mine").addResourceAttribute("telemetry.sdk.name", "mine");
        assertTrue(config.resourceAttributes.isEmpty());
        assertEquals(5, harness.warnings("addResourceAttribute").size());

        config.addHeader(null, "v").addHeader("", "v").addHeader("X", null).addHeader("X\r\nY", "v").addHeader("X", "v\nInjected: 1")
            .addHeader("X:Y", "v").addHeader("Content-Type", "text/plain").addHeader("Content-ENCODING", "br");
        assertEquals(Collections.singletonMap("X-Countly-App-Key", "app-key"), config.requestHeaders());
        assertEquals(8, harness.warnings("addHeader").size());

        config.addTracePropagationTarget(null).addTracePropagationTarget(" ").addTracePropagationTarget("https://a.example")
            .addTracePropagationTarget("a.example:80").addTracePropagationTarget("*");
        assertTrue(config.tracePropagationTargets.isEmpty());
        assertEquals(5, harness.warnings("addTracePropagationTarget").size());
    }

    @Test public void telemetryDoesNotStartWithoutAnAppKeyAServerAndAContext() {
        Application app = new Application();
        assertEquals("the context is missing", new CountlyOtelConfig(null, "k", "https://c.example").startProblem());
        for (String key : new String[] { null, "", "  ", "a\nb" }) {
            assertEquals("the app key is missing or invalid", new CountlyOtelConfig(app, key, "https://c.example").startProblem());
        }
        for (String url : new String[] { null, "", "c.example", "ftp://c.example", "https://", "https://c.example?app_key=1", "https://c.example#a", "https://c example", "https://c.example:99999" }) {
            assertEquals("the server URL is missing or invalid", new CountlyOtelConfig(app, "k", url).startProblem());
        }
        for (String url : new String[] { "", "collector:4318", "file:///tmp" }) {
            assertEquals("the endpoint is invalid", Harness.config().setEndpoint(url).startProblem());
        }
    }

    @Test public void trailingSlashesAreLeftOutOfTheAddress() {
        Application app = new Application();
        assertEquals("https://c.example/countly/v2", new CountlyOtelConfig(app, "k", " https://c.example/countly// ").baseEndpoint());
        assertEquals("http://collector:4318", Harness.config().setEndpoint("http://collector:4318/").baseEndpoint());
        assertEquals("https://countly.example/v2", Harness.config().setEndpoint("http://collector:4318").setEndpoint(null).baseEndpoint());
    }

    @Test public void theAppKeyGoesOnlyToTheCountlyServer() {
        assertEquals("app-key", Harness.config().setEndpoint("https://COUNTLY.example:443/other").requestHeaders().get("X-Countly-App-Key"));
        assertTrue(Harness.config().setEndpoint("https://collector.example/v2").requestHeaders().isEmpty());
        assertTrue(Harness.config().setEndpoint("http://countly.example/v2").requestHeaders().isEmpty());
        assertTrue(Harness.config().setEndpoint("https://countly.example:8443/v2").requestHeaders().isEmpty());
        assertEquals(Collections.singletonMap("x-countly-app-key", "other-key"),
            Harness.config().addHeader("x-countly-app-key", "other-key").requestHeaders());
    }

    @Test public void aServerCanHaveAnyHostTheNetworkKnows() {
        Application app = new Application();
        String[][] hosts = { { "http://my_server:8080", "my_server" }, { "https://m\u00fcnchen.example", "xn--mnchen-3ya.example" }, { "http://[::1]:8080", "::1" } };
        for (String[] host : hosts) {
            CountlyOtelConfig config = new CountlyOtelConfig(app, "k", host[0]);
            assertNull(host[0], config.startProblem());
            assertEquals(host[1], CountlyOtelConfig.hostOf(CountlyOtelConfig.httpAddress(host[0])));
            assertEquals("k", config.requestHeaders().get("X-Countly-App-Key"));
        }
    }
}
