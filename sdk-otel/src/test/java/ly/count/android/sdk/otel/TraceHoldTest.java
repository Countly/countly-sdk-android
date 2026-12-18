package ly.count.android.sdk.otel;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** The hold of the traces outside the sampled share: when it decides, and what it sends. */
public class TraceHoldTest {

    private long nowMs = 1_000_000L;
    private final List<SpanData> sent = new ArrayList<>();
    private final Clock clock = new Clock() {
        @Override public long now() {
            return TimeUnit.MILLISECONDS.toNanos(nowMs);
        }

        @Override public long nanoTime() {
            return now();
        }
    };
    private final Tracer tracer = SdkTracerProvider.builder()
        .setClock(clock)
        .setSampler(new io.opentelemetry.sdk.trace.samplers.Sampler() {
            @Override public SamplingResult shouldSample(Context c, String t, String n, io.opentelemetry.api.trace.SpanKind k, io.opentelemetry.api.common.Attributes a, List<io.opentelemetry.sdk.trace.data.LinkData> l) {
                return SamplingResult.recordOnly();
            }

            @Override public String getDescription() {
                return "recordOnly";
            }
        })
        .build()
        .get("test");
    private final TraceHold hold = new TraceHold(3000, clock, (span, period) -> sent.add(span));
    private final ConsentPeriod period = new ConsentPeriod();

    /**
     * @param name the span's name
     * @param parent its parent, null for a root
     * @return the span, started now
     */
    private Span start(String name, Span parent) {
        return tracer.spanBuilder(name).setParent(parent == null ? Context.root() : Context.root().with(parent)).startSpan();
    }

    /**
     * Ends a span and gives it to the hold.
     *
     * @param span the span
     */
    private void end(Span span) {
        span.end();
        hold.add(((ReadableSpan) span).toSpanData(), period);
    }

    /** @return the names of the spans sent */
    private List<String> sentNames() {
        List<String> names = new ArrayList<>();
        for (SpanData span : sent) {
            names.add(span.getName());
        }
        return names;
    }

    @Test public void writesTheThresholdOfAShare() {
        assertEquals("8", TraceHold.thresholdOf(0.5));
        assertEquals("c", TraceHold.thresholdOf(0.25));
        assertEquals("e666666666666", TraceHold.thresholdOf(0.1));
        assertEquals("ffbe76c8b4395", TraceHold.thresholdOf(0.001));
    }

    @Test public void sendsATraceThatWentWrongOnceItsRootEndsAndFollowsTheDecisionForLaterSpans() {
        Span root = start("root", null);
        Span child = start("child", root);
        child.setStatus(StatusCode.ERROR);
        end(child);
        assertTrue("nothing goes before the root ends", sent.isEmpty());
        Span late = start("late", root);
        end(root);
        end(late);
        assertEquals(java.util.Arrays.asList("child", "root", "late"), sentNames());
        for (SpanData span : sent) {
            assertEquals("th:0", span.getSpanContext().getTraceState().get("ot"));
            assertTrue(span.getSpanContext().isSampled());
        }
        Span fine = start("fine", null);
        Span failedLater = start("failed later", fine);
        end(fine);
        failedLater.setStatus(StatusCode.ERROR);
        end(failedLater);
        assertEquals(3, sent.size());
    }

    @Test public void decidesATraceHeldTooLongAsItStandsAndForgetsOldDecisions() {
        Span running = start("running", null);
        Span failed = start("failed", running);
        failed.setStatus(StatusCode.ERROR);
        end(failed);
        nowMs += TraceHold.MAX_HOLD_MS + 1;
        end(start("other", null));
        assertEquals(java.util.Collections.singletonList("failed"), sentNames());
        nowMs += TraceHold.MAX_HOLD_MS + 1;
        end(start("another", null));
        Span afterwards = start("afterwards", running);
        afterwards.setStatus(StatusCode.ERROR);
        end(afterwards);
        assertEquals("a new span of a forgotten trace is judged again", 1, sent.size());
        end(running);
        assertEquals(java.util.Arrays.asList("failed", "afterwards", "running"), sentNames());
    }

    @Test public void holdsAtMostMaxHeldSpansDecidingTheOldestTraceFirst() {
        Span old = start("old", null);
        Span failed = start("failed", old);
        failed.setStatus(StatusCode.ERROR);
        end(failed);
        nowMs += 1;
        Span running = start("running", null);
        for (int i = 0; i < TraceHold.MAX_HELD_SPANS; i++) {
            end(start("child", running));
        }
        assertEquals(java.util.Collections.singletonList("failed"), sentNames());
    }

    @Test public void judgesEverythingHeldOnDemand() {
        Span running = start("running", null);
        Span slow = start("slow", running);
        nowMs += 3001;
        end(slow);
        hold.decideAll();
        assertEquals(java.util.Collections.singletonList("slow"), sentNames());
    }
}
