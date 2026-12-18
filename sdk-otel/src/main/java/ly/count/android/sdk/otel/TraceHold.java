package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Holds the spans of the traces outside the sampled share until the first span of the trace in this app ends. Then the
 * trace is sent when one of its spans failed, recorded an exception or took longer than the limit, and dropped
 * otherwise. Every span carries in its trace state how many spans it stands for (OpenTelemetry's sampling threshold,
 * the "th" value of the "ot" entry), so the server can count the real traffic.
 */
final class TraceHold {

    /** Receives a span to send, with the consent period it was started in. */
    interface Sender {
        /**
         * @param span the span
         * @param startedIn the consent period it was started in
         */
        void send(@NonNull SpanData span, @NonNull ConsentPeriod startedIn);
    }

    static final int MAX_HELD_SPANS = 2000;
    static final long MAX_HOLD_MS = TimeUnit.MINUTES.toMillis(5);
    private static final long SWEEP_EVERY_MS = 1000;
    /** A span kept whatever the share stands for itself. */
    static final String KEPT_WHOLE = "th:0";

    /** The spans of one trace waiting for its decision. */
    private static final class Held {
        final long sinceMs;
        final List<SpanData> spans = new ArrayList<>();
        final List<ConsentPeriod> periods = new ArrayList<>();
        boolean bad;

        Held(long sinceMs) {
            this.sinceMs = sinceMs;
        }
    }

    /** A decision made for a trace, for its spans that end later. */
    private static final class Decided {
        final boolean keep;
        final long atMs;

        Decided(boolean keep, long atMs) {
            this.keep = keep;
            this.atMs = atMs;
        }
    }

    private final long slowerThanNanos;
    @NonNull private final Clock clock;
    @NonNull private final Sender sender;
    private final Map<String, Held> traces = new HashMap<>();
    private final Map<String, Decided> decided = new HashMap<>();
    private int held = 0;
    private long sweptAtMs = 0;

    /**
     * @param slowerThanMs a trace with a span that took longer is kept
     * @param clock gives the time
     * @param sender sends a kept span
     */
    TraceHold(long slowerThanMs, @NonNull Clock clock, @NonNull Sender sender) {
        this.slowerThanNanos = TimeUnit.MILLISECONDS.toNanos(slowerThanMs);
        this.clock = clock;
        this.sender = sender;
    }

    /**
     * The OpenTelemetry sampling threshold of a share: the hex digits of (1 - share) * 2^56, without trailing zeros. A
     * double holds 13 of the 14 digits exactly; the last one would only show how the share is stored.
     *
     * @param share the share of traces kept, from 0 to below 1
     * @return the "th" value
     */
    static @NonNull String thresholdOf(double share) {
        double rest = 1 - share;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < 13; i++) {
            rest *= 16;
            int digit = Math.min(15, (int) Math.floor(rest));
            digits.append(Character.forDigit(digit, 16));
            rest -= digit;
        }
        int end = digits.length();
        while (end > 1 && digits.charAt(end - 1) == '0') {
            end--;
        }
        return digits.substring(0, end);
    }

    /**
     * @param state a trace state
     * @param value the value of its "ot" entry
     * @return the trace state with the "ot" entry set
     */
    static @NonNull TraceState withThreshold(@NonNull TraceState state, @NonNull String value) {
        return state.toBuilder().put("ot", value).build();
    }

    /**
     * Takes an ended span outside the share: holds it, or follows the decision already made for its trace.
     *
     * @param span the span
     * @param startedIn the consent period it was started in
     */
    void add(@NonNull SpanData span, @NonNull ConsentPeriod startedIn) {
        List<SpanData> spans = new ArrayList<>();
        List<ConsentPeriod> periods = new ArrayList<>();
        synchronized (this) {
            long nowMs = TimeUnit.NANOSECONDS.toMillis(clock.now());
            if (nowMs - sweptAtMs >= SWEEP_EVERY_MS) {
                sweptAtMs = nowMs;
                forget(nowMs, spans, periods);
            }
            String traceId = span.getTraceId();
            Decided decision = decided.get(traceId);
            if (decision != null) {
                if (decision.keep) {
                    spans.add(span);
                    periods.add(startedIn);
                }
            } else {
                Held trace = traces.get(traceId);
                if (trace == null) {
                    trace = new Held(nowMs);
                    traces.put(traceId, trace);
                }
                trace.spans.add(span);
                trace.periods.add(startedIn);
                trace.bad |= isBad(span);
                held++;
                SpanContext parent = span.getParentSpanContext();
                if (!parent.isValid() || parent.isRemote()) {
                    decide(traceId, nowMs, spans, periods);
                }
                while (held > MAX_HELD_SPANS) {
                    decide(oldest(), nowMs, spans, periods);
                }
            }
        }
        send(spans, periods);
    }

    /** Judges every trace held now as it stands, as when the app goes to the background or telemetry ends. */
    void decideAll() {
        List<SpanData> spans = new ArrayList<>();
        List<ConsentPeriod> periods = new ArrayList<>();
        synchronized (this) {
            long nowMs = TimeUnit.NANOSECONDS.toMillis(clock.now());
            for (String traceId : new ArrayList<>(traces.keySet())) {
                decide(traceId, nowMs, spans, periods);
            }
        }
        send(spans, periods);
    }

    /**
     * @param span an ended span
     * @return true when it failed, recorded an exception or was slow
     */
    private boolean isBad(@NonNull SpanData span) {
        if (span.getStatus().getStatusCode() == StatusCode.ERROR || span.getEndEpochNanos() - span.getStartEpochNanos() > slowerThanNanos) {
            return true;
        }
        for (EventData event : span.getEvents()) {
            if ("exception".equals(event.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Takes a held trace out: its spans go to the lists when it went wrong. The decision is kept for its later spans.
     * Called with the lock.
     *
     * @param traceId the trace, or null for none
     * @param nowMs the time now
     * @param spans receives the spans to send
     * @param periods receives their consent periods
     */
    private void decide(@Nullable String traceId, long nowMs, @NonNull List<SpanData> spans, @NonNull List<ConsentPeriod> periods) {
        Held trace = traceId == null ? null : traces.remove(traceId);
        if (trace == null) {
            return;
        }
        held -= trace.spans.size();
        decided.put(traceId, new Decided(trace.bad, nowMs));
        if (trace.bad) {
            spans.addAll(trace.spans);
            periods.addAll(trace.periods);
        }
    }

    /** @return the trace held the longest, null when none is. Called with the lock. */
    private @Nullable String oldest() {
        String oldest = null;
        long since = Long.MAX_VALUE;
        for (Map.Entry<String, Held> entry : traces.entrySet()) {
            if (entry.getValue().sinceMs < since) {
                since = entry.getValue().sinceMs;
                oldest = entry.getKey();
            }
        }
        return oldest;
    }

    /**
     * Judges the traces held too long as they stand, and forgets old decisions. Called with the lock.
     *
     * @param nowMs the time now
     * @param spans receives the spans to send
     * @param periods receives their consent periods
     */
    private void forget(long nowMs, @NonNull List<SpanData> spans, @NonNull List<ConsentPeriod> periods) {
        for (String traceId : new ArrayList<>(traces.keySet())) {
            if (nowMs - traces.get(traceId).sinceMs > MAX_HOLD_MS) {
                decide(traceId, nowMs, spans, periods);
            }
        }
        for (Iterator<Decided> it = decided.values().iterator(); it.hasNext(); ) {
            if (nowMs - it.next().atMs > MAX_HOLD_MS) {
                it.remove();
            }
        }
    }

    /**
     * Sends kept spans, outside the lock, each sampled and standing for itself.
     *
     * @param spans the spans
     * @param periods their consent periods
     */
    private void send(@NonNull List<SpanData> spans, @NonNull List<ConsentPeriod> periods) {
        for (int i = 0; i < spans.size(); i++) {
            sender.send(keptWhole(spans.get(i)), periods.get(i));
        }
    }

    /**
     * @param span an ended span outside the share
     * @return the span as it is sent when its trace went wrong: sampled, and standing for itself
     */
    static @NonNull SpanData keptWhole(@NonNull SpanData span) {
        SpanContext context = span.getSpanContext();
        SpanContext sent = SpanContext.create(context.getTraceId(), context.getSpanId(), TraceFlags.getSampled(), withThreshold(context.getTraceState(), KEPT_WHOLE));
        return new DelegatingSpanData(span) {
            @Override public SpanContext getSpanContext() {
                return sent;
            }
        };
    }
}
