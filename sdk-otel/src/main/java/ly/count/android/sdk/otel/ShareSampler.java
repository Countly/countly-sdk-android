package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import java.util.List;

/**
 * Keeps a share of the traces, whole. A span follows its parent in this app, and otherwise its trace ID decides, also when
 * another system started the trace: that one's choice does not raise the share the app asked for.
 */
final class ShareSampler implements Sampler {

    @NonNull private final Sampler byTraceId;

    /** @param share the share of traces to keep, from 0 to 1 */
    ShareSampler(double share) {
        byTraceId = Sampler.traceIdRatioBased(share);
    }

    @Override public SamplingResult shouldSample(@NonNull Context parentContext, @NonNull String traceId, @NonNull String name,
        @NonNull SpanKind spanKind, @NonNull Attributes attributes, @NonNull List<LinkData> parentLinks) {
        SpanContext parent = Span.fromContext(parentContext).getSpanContext();
        if (parent.isValid() && !parent.isRemote()) {
            return parent.isSampled() ? SamplingResult.recordAndSample() : SamplingResult.drop();
        }
        return byTraceId.shouldSample(parentContext, traceId, name, spanKind, attributes, parentLinks);
    }

    @Override public String getDescription() {
        return "ShareSampler{" + byTraceId.getDescription() + "}";
    }
}
