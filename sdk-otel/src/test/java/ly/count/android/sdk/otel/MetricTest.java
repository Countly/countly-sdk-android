package ly.count.android.sdk.otel;

import io.opentelemetry.proto.metrics.v1.AggregationTemporality;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.NumberDataPoint;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MetricTest {

    private static final long MS = 1_000_000L;

    @Rule public final Harness harness = new Harness();

    @Test public void aGaugeSendsItsLastReading() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.recordMetric("queue.depth", 4, null);
        harness.nowMs += 3;
        engine.recordMetric("queue.depth", -2.5, null);
        harness.flush(engine);

        Metric metric = harness.metrics().get(0);
        assertEquals("queue.depth", metric.getName());
        assertEquals("", metric.getUnit());
        assertEquals(1, metric.getGauge().getDataPointsCount());
        NumberDataPoint point = metric.getGauge().getDataPoints(0);
        assertEquals(-2.5, point.getAsDouble(), 0);
        assertEquals((Harness.NOW_MS + 3) * MS, point.getTimeUnixNano());
        assertEquals(Signal.METRICS, harness.sent().get(0).signal);
    }

    @Test public void aCounterSendsWhatWasAddedSinceTheLastTime() throws Exception {
        TelemetryEngine engine = harness.start();
        MetricOptions options = new MetricOptions().setType("COUNTER").setUnit("{click}").setDescription("Clicks").addAttribute("screen", "home");
        engine.recordMetric("clicks", 1, options);
        engine.recordMetric("clicks", 2.5, options);
        engine.recordMetric("clicks", 7, new MetricOptions().setType("counter").setUnit("{click}").addAttribute("screen", "cart"));
        harness.nowMs += 10;
        harness.flush(engine);
        engine.recordMetric("clicks", 4, options);
        harness.nowMs += 10;
        harness.flush(engine);
        harness.flush(engine);

        List<Metric> metrics = harness.metrics();
        assertEquals("nothing is sent for a counter that did not move", 2, metrics.size());
        Metric first = metrics.get(0);
        assertEquals("{click}", first.getUnit());
        assertEquals("Clicks", first.getDescription());
        assertTrue(first.getSum().getIsMonotonic());
        assertEquals(AggregationTemporality.AGGREGATION_TEMPORALITY_DELTA, first.getSum().getAggregationTemporality());
        assertEquals(2, first.getSum().getDataPointsCount());
        for (NumberDataPoint point : first.getSum().getDataPointsList()) {
            boolean home = Otlp.map(point.getAttributesList()).equals(Collections.singletonMap("screen", "home"));
            assertEquals(home ? 3.5 : 7, point.getAsDouble(), 0);
            assertEquals((Harness.NOW_MS + 10) * MS, point.getTimeUnixNano());
        }
        NumberDataPoint second = metrics.get(1).getSum().getDataPoints(0);
        assertEquals(4, second.getAsDouble(), 0);
        assertEquals((Harness.NOW_MS + 10) * MS, second.getStartTimeUnixNano());
        assertEquals((Harness.NOW_MS + 20) * MS, second.getTimeUnixNano());
    }

    @Test public void unusualNumbers() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.recordMetric("zero", 0, null);
        engine.recordMetric("largest", Double.MAX_VALUE, null);
        engine.recordMetric("smallest", Double.MIN_VALUE, null);
        engine.recordMetric("big.whole", 9_007_199_254_740_991.0, null);
        for (double unusable : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY }) {
            engine.recordMetric("unusable", unusable, null);
        }
        MetricOptions counter = new MetricOptions().setType("counter");
        engine.recordMetric("count", 0, counter);
        engine.recordMetric("down", -1, counter);
        engine.recordMetric("overflow", Double.MAX_VALUE, counter);
        engine.recordMetric("overflow", Double.MAX_VALUE, counter);
        harness.flush(engine);

        List<String> seen = new ArrayList<>();
        for (Metric metric : harness.metrics()) {
            List<NumberDataPoint> points = metric.hasSum() ? metric.getSum().getDataPointsList() : metric.getGauge().getDataPointsList();
            seen.add(metric.getName() + (points.isEmpty() ? "" : "=" + points.get(0).getAsDouble()));
        }
        Collections.sort(seen);
        assertEquals(Arrays.asList("big.whole=9.007199254740991E15", "count=0.0", "largest=1.7976931348623157E308", "overflow", "smallest=4.9E-324", "zero=0.0"), seen);
        assertEquals(3, harness.warnings("is not a finite number").size());
        assertEquals(1, harness.warnings("cannot go down").size());
        assertEquals(1, harness.warnings("[overflow] add up to more").size());
    }

    @Test public void invalidCallsAreIgnoredWithAWarning() {
        TelemetryEngine engine = harness.start();
        for (String name : new String[] { null, "", "1st", "with space", new String(new char[256]).replace('\0', 'a') }) {
            engine.recordMetric(name, 1, null);
        }
        engine.recordMetric("m", 1, new MetricOptions().setType("histogram"));
        harness.flush(engine);
        assertTrue(harness.sent().isEmpty());
        assertEquals(5, harness.warnings("is not a metric name").size());
        assertEquals(1, harness.warnings("is not a metric type").size());
    }

    @Test public void aMetricKeepsTheTypeAndUnitOfItsFirstValue() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.recordMetric("load", 1, new MetricOptions().setUnit("ms"));
        engine.recordMetric("load", 2, new MetricOptions().setUnit("s"));
        engine.recordMetric("load", 3, new MetricOptions().setUnit("ms").setType("counter"));
        harness.flush(engine);
        assertEquals(1, harness.metrics().size());
        assertEquals("ms", harness.metrics().get(0).getUnit());
        assertEquals(1, harness.metrics().get(0).getGauge().getDataPoints(0).getAsDouble(), 0);
        assertEquals(2, harness.warnings("[load] is a gauge in [ms]").size());
    }

    @Test public void theNumberOfMetricsAndOfAttributesIsBounded() throws Exception {
        TelemetryEngine engine = harness.start(Harness.manualConfig().setAttributeCountLimit(1));
        for (int i = 0; i < TelemetryEngine.MOST_METRICS + 5; i++) {
            engine.recordMetric("m" + i, 1, new MetricOptions().addAttribute("a", 1).addAttribute("b", 2));
        }
        harness.flush(engine);
        assertEquals(TelemetryEngine.MOST_METRICS, harness.metrics().size());
        assertEquals(1, harness.metrics().get(0).getGauge().getDataPoints(0).getAttributesCount());
        assertEquals(5, harness.warnings("there are already 1000 metrics").size());
    }

    @Test public void metricsAreSentByTimeWithoutAFlush() throws Exception {
        TelemetryEngine engine = harness.start(Harness.config().setScheduledDelayMillis(20), 200);
        engine.recordMetric("a", 1, null);
        harness.nowMs += 199;
        harness.awaitConsentChecks(3);
        assertTrue("not before the interval is over", harness.sent().isEmpty());
        harness.nowMs += 1;
        harness.awaitSent(1);
        assertEquals(1, harness.metrics().size());
    }

    @Test public void valuesBelongToTheDeviceIdTheyWereRecordedWith() throws Exception {
        TelemetryEngine engine = harness.start();
        MetricOptions counter = new MetricOptions().setType("counter");
        engine.recordMetric("clicks", 1, counter);
        harness.deviceId = "device-2";
        engine.recordMetric("clicks", 2, counter);
        harness.flush(engine);

        List<String> seen = new ArrayList<>();
        for (ResourceMetrics resource : Otlp.metrics(harness.sent().get(0).body).getResourceMetricsList()) {
            seen.add(Otlp.map(resource.getResource().getAttributesList()).get("device.id") + "="
                + resource.getScopeMetrics(0).getMetrics(0).getSum().getDataPoints(0).getAsDouble());
        }
        assertEquals(Arrays.asList("device-1=1.0", "device-2=2.0"), seen);
    }

    @Test public void deviceMetricsAreReadOnlyInTheForeground() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.setDeviceMetrics((reader, hasSeenScreen) -> {
            reader.recordMetric("device.memory.total", 1, null);
            return true;
        });
        harness.flush(engine);
        assertTrue(harness.sent().isEmpty());
        engine.setForeground(true);
        assertEquals(1, harness.awaitSent(1).size());
        engine.setForeground(false);
        harness.flush(engine);
        harness.flush(engine);
        assertEquals(1, harness.sent().size());
        assertFalse(engine.awaitsMetrics());
    }

    /** A reader that records one metric each time. */
    private static boolean readOne(TelemetryEngine engine, boolean hasSeenScreen) {
        engine.recordMetric("device.memory.total", 1, null);
        return true;
    }

    @Test public void deviceMetricsStartWithAConsentThatComesLater() throws Exception {
        harness.consent = false;
        TelemetryEngine engine = harness.start(Harness.config().setScheduledDelayMillis(20));
        engine.setDeviceMetrics(MetricTest::readOne);
        engine.setForeground(true);
        harness.awaitConsentChecks(5);
        harness.consent = true;
        harness.awaitSent(1);
        assertEquals("device.memory.total", harness.metrics().get(0).getName());
    }

    @Test public void aWrongGuessAboutTheForegroundEndsWithTheFirstReading() throws Exception {
        TelemetryEngine engine = harness.start();
        boolean[] isVisible = { false };
        engine.setDeviceMetrics((receiver, hasSeenScreen) -> (hasSeenScreen || isVisible[0]) && readOne(receiver, hasSeenScreen));
        engine.assumeForeground();
        harness.flush(engine);
        assertFalse("the timer stops", engine.awaitsMetrics());
        assertTrue(harness.sent().isEmpty());

        engine.setForeground(true);
        harness.flush(engine);
        assertTrue("a screen that opened is no guess", engine.awaitsMetrics());
        assertFalse(harness.metrics().isEmpty());

        engine.setForeground(false);
        harness.flush(engine);
        assertFalse(engine.awaitsMetrics());
    }

    @Test public void aFailingReaderDoesNotKeepTheRestFromBeingSent() throws Exception {
        TelemetryEngine engine = harness.start();
        engine.setDeviceMetrics((receiver, hasSeenScreen) -> {
            throw new SecurityException("not allowed");
        });
        engine.setForeground(true);
        engine.emitLog("a", null);
        harness.flush(engine);
        assertEquals("a", harness.onlyLog().getBody().getStringValue());
        assertFalse(harness.warnings("readDeviceMetrics, failed").isEmpty());
    }
}
