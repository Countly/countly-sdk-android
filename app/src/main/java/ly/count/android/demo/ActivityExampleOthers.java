package ly.count.android.demo;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import ly.count.android.sdk.AdRevenueDetails;
import ly.count.android.sdk.AttributionIndirectKey;
import ly.count.android.sdk.Countly;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

@SuppressWarnings("UnusedParameters")
public class ActivityExampleOthers extends AppCompatActivity {
    Activity activity;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        activity = this;
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_example_others);
    }

    public void onClickClearRequestQueue(View v) {
        Countly.sharedInstance().requestQueue().flushQueues();
        Toast.makeText(this, "Request queue cleared", Toast.LENGTH_SHORT).show();
    }

    public void onClickSendStoredRequests(View v) {
        Countly.sharedInstance().requestQueue().attemptToSendStoredRequests();
        Toast.makeText(this, "Sending stored requests", Toast.LENGTH_SHORT).show();
    }

    public void onAddDirectRequestClick(View v) {
        Map<String, String> requestMap = new ConcurrentHashMap<>();
        requestMap.put("city", "Istanbul");
        requestMap.put("country_code", "TR");
        requestMap.put("ip_address", "41.0082,28.9784");

        try {
            JSONObject event = new JSONObject();
            event.putOpt("key", "test");
            event.putOpt("count", "201");
            event.putOpt("sum", "2010");
            event.putOpt("dur", "2010");

            JSONObject ffJson = new JSONObject();
            ffJson.putOpt("type", "FF");
            ffJson.putOpt("start_time", 123_456_789);
            ffJson.putOpt("end_time", 123_456_789);

            JSONObject skipJson = new JSONObject();
            skipJson.putOpt("type", "skip");
            skipJson.putOpt("start_time", 123_456_789);
            skipJson.putOpt("end_time", 123_456_789);

            JSONObject resumeJson = new JSONObject();
            resumeJson.putOpt("type", "resume_play");
            resumeJson.putOpt("start_time", 123_456_789);
            resumeJson.putOpt("end_time", 123_456_789);

            JSONArray trickPlay = new JSONArray();
            trickPlay.put(ffJson);
            trickPlay.put(skipJson);
            trickPlay.put(resumeJson);

            JSONObject segmentation = new JSONObject();
            segmentation.putOpt("trickplay", trickPlay);
            event.putOpt("segmentation", segmentation);

            JSONArray events = new JSONArray();
            events.put(event);
            requestMap.put("events", events.toString());
        } catch (JSONException e) {
            Log.e("Countly", "Failed to create JSON object", e);
        }
        Countly.sharedInstance().requestQueue().addDirectRequest(requestMap);
        Toast.makeText(this, "Direct request added", Toast.LENGTH_SHORT).show();
    }

    public void onClickTestCrashFilterSample(View v) {
        Countly.sharedInstance().crashes().recordUnhandledException(new Throwable("A really secret exception"));
        Toast.makeText(this, "Secret crash recorded (should be filtered)", Toast.LENGTH_SHORT).show();
    }

    public void onClickReportDirectAttribution(View v) {
        Countly.sharedInstance().attribution().recordDirectAttribution("countly", "{'cid':'campaign_id', 'cuid':'campaign_user_id'}");
        Toast.makeText(this, "Direct attribution reported", Toast.LENGTH_SHORT).show();
    }

    public void onClickReportIndirectAttribution(View v) {
        Map<String, String> attributionValues = new ConcurrentHashMap<>();
        attributionValues.put(AttributionIndirectKey.AdvertisingID, "12345");
        Countly.sharedInstance().attribution().recordIndirectAttribution(attributionValues);
        Toast.makeText(this, "Indirect attribution reported", Toast.LENGTH_SHORT).show();
    }

    public void onClickAttributionTest(View v) {
        Countly.sharedInstance().attribution().recordDirectAttribution("_special_test", "{'test_object':'some value', 'other value':'123'}");
        Toast.makeText(this, "Attribution test reported", Toast.LENGTH_SHORT).show();
    }

    /**
     * Reports a link the way an activity does it in onNewIntent, links that start an activity are captured by the SDK
     */
    public void onClickRecordDeepLink(View v) {
        Countly.sharedInstance().attribution().recordDeepLink(Uri.parse("https://example.com/product/42?utm_source=demo&utm_campaign=spring"));
        Toast.makeText(this, "Deep link recorded", Toast.LENGTH_SHORT).show();
    }

    /**
     * Reports what one ad impression earned, as the impression callback of an ad mediation SDK does
     */
    public void onClickRecordAdRevenue(View v) {
        AdRevenueDetails details = new AdRevenueDetails()
            .setNetwork("AdMob")
            .setPlacement("home_banner")
            .setFormat("banner")
            .setCurrency("USD")
            .setPrecision("estimated");
        Countly.sharedInstance().attribution().recordAdRevenue(0.0042, details);
        Toast.makeText(this, "Ad revenue recorded", Toast.LENGTH_SHORT).show();
    }
}
