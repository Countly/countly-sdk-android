package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingDecision;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import java.util.List;

/**
 * Keeps a share of the traces, whole. A span follows its parent in this app, and otherwise its trace ID decides, also when
 * another system started the trace: that one's choice does not raise the share the app asked for. Below a share of 1 the
 * other traces are recorded too, for {@link TraceHold} to keep the ones that went wrong, and a kept trace says in its
 * trace state how many traces it stands for.
 */
final class ShareSampler implements Sampler {

    @NonNull private final Sampler byTraceId;
    /** The "ot" trace state entry of a trace in the share, null when every trace is kept. */
    @Nullable private final String inShare;

    /** @param share the share of traces to keep, from 0 to 1 */
    ShareSampler(double share) {
        byTraceId = Sampler.traceIdRatioBased(share);
        inShare = share < 1 ? "th:" + TraceHold.thresholdOf(share) : null;
    }

    @Override public SamplingResult shouldSample(@NonNull Context parentContext, @NonNull String traceId, @NonNull String name,
        @NonNull SpanKind spanKind, @NonNull Attributes attributes, @NonNull List<LinkData> parentLinks) {
        SpanContext parent = Span.fromContext(parentContext).getSpanContext();
        if (parent.isValid() && !parent.isRemote()) {
            if (parent.isSampled()) {
                return SamplingResult.recordAndSample();
            }
            return inShare == null ? SamplingResult.drop() : SamplingResult.recordOnly();
        }
        SamplingResult byId = byTraceId.shouldSample(parentContext, traceId, name, spanKind, attributes, parentLinks);
        if (inShare == null) {
            return byId;
        }
        if (byId.getDecision() != SamplingDecision.RECORD_AND_SAMPLE) {
            return SamplingResult.recordOnly();
        }
        String entry = inShare;
        return new SamplingResult() {
            @Override public SamplingDecision getDecision() {
                return SamplingDecision.RECORD_AND_SAMPLE;
            }

            @Override public Attributes getAttributes() {
                return Attributes.empty();
            }

            @Override public TraceState getUpdatedTraceState(TraceState parentTraceState) {
                return TraceHold.withThreshold(parentTraceState, entry);
            }
        };
    }

    @Override public String getDescription() {
        return "ShareSampler{" + byTraceId.getDescription() + "}";
    }
}
