package ly.count.android.demo;

import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import java.io.IOException;
import java.util.Collections;
import ly.count.android.sdk.Countly;
import ly.count.android.sdk.otel.CountlyOtel;
import ly.count.android.sdk.otel.CountlyOtelInterceptor;
import ly.count.android.sdk.otel.CountlySpan;
import ly.count.android.sdk.otel.LogOptions;
import ly.count.android.sdk.otel.MetricOptions;
import ly.count.android.sdk.otel.SpanOptions;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Shows OpenTelemetry traces, metrics and logs. Telemetry itself is started in {@link App}. */
public class ActivityExampleOpenTelemetry extends AppCompatActivity {

    private static final String[] APM = { Countly.CountlyFeatureNames.apm };

    private final OkHttpClient client = new OkHttpClient.Builder().addInterceptor(new CountlyOtelInterceptor()).build();
    private TextView state;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_example_open_telemetry);
        state = findViewById(R.id.txtTelemetryState);
        showState();

        findViewById(R.id.btnSpan).setOnClickListener(v -> recordCheckout());
        findViewById(R.id.btnFailedSpan).setOnClickListener(v -> {
            CountlyOtel.startSpan("demo.load_cart").recordException(new IOException("the cart file is damaged")).end();
            toast("Recorded a span with an exception");
        });
        findViewById(R.id.btnMetrics).setOnClickListener(v -> {
            CountlyOtel.recordMetric("demo.clicks", 1, new MetricOptions().setType("counter").setUnit("{click}").addAttribute("button", "metrics"));
            CountlyOtel.recordMetric("demo.cart.value", 12.5, new MetricOptions().setUnit("EUR"));
            toast("Recorded a counter and a gauge");
        });
        findViewById(R.id.btnRequest).setOnClickListener(v -> request("https://count.ly/?token=secret&page=1"));
        findViewById(R.id.btnFailedRequest).setOnClickListener(v -> request("https://does-not-exist.invalid/"));
        findViewById(R.id.btnConsent).setOnClickListener(v -> {
            if (Countly.sharedInstance().consent().getConsent(Countly.CountlyFeatureNames.apm)) {
                Countly.sharedInstance().consent().removeConsent(APM);
            } else {
                Countly.sharedInstance().consent().giveConsent(APM);
            }
            showState();
        });
        findViewById(R.id.btnFlush).setOnClickListener(v -> {
            CountlyOtel.flush();
            toast("Sending what is waiting");
        });
        findViewById(R.id.btnCrash).setOnClickListener(v -> {
            throw new IllegalStateException("A crash of the OpenTelemetry example");
        });
    }

    /** Records a span with a child span, an event, and a log that belongs to it. */
    private void recordCheckout() {
        CountlySpan checkout = CountlyOtel.startSpan("demo.checkout", new SpanOptions().addAttribute("cart.items", 3));
        CountlySpan payment = CountlyOtel.startSpan("demo.payment", new SpanOptions().setKind("client").setParent(checkout));
        payment.addEvent("card accepted", Collections.singletonMap("attempt", 1)).setStatus("ok").end();
        CountlyOtel.emitLog("Order placed", new LogOptions().setSpan(checkout).addAttribute("cart.items", 3));
        checkout.setStatus("ok").end();
        toast("Recorded trace " + checkout.getTraceId());
    }

    /**
     * Sends a request, which the client's interceptor records.
     *
     * @param url where to
     */
    private void request(@NonNull String url) {
        client.newCall(new Request.Builder().url(url).build()).enqueue(new Callback() {
            @Override public void onFailure(@NonNull Call call, @NonNull IOException e) {
                runOnUiThread(() -> toast("Failed: " + e.getMessage()));
            }

            @Override public void onResponse(@NonNull Call call, @NonNull Response response) {
                response.close();
                runOnUiThread(() -> toast("Answered with " + response.code()));
            }
        });
    }

    /** Shows whether telemetry is recorded. */
    private void showState() {
        state.setText(CountlyOtel.isActive() ? "Telemetry is being recorded" : "Telemetry is off: it is not started, or has no \"apm\" consent");
    }

    /**
     * Shows a short message.
     *
     * @param text the message
     */
    private void toast(@NonNull String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
