/*
Copyright (c) 2012, 2013, 2014 Countly

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
*/
package ly.count.android.sdk;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.telephony.TelephonyManager;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@RunWith(AndroidJUnit4.class)
public class DeviceInfoTests {

    DeviceInfo regularDeviceInfo;

    @Before
    public void setUp() {
        Countly.sharedInstance().setLoggingEnabled(true);
        regularDeviceInfo = new DeviceInfo(null);
    }

    @Test
    public void testGetOS() {
        assertEquals("Android", regularDeviceInfo.mp.getOS());
    }

    /**
     * The running time sent with crash reports comes from the monotonic clock, which a change of the device clock
     * does not move
     */
    @Test
    public void testGetRunningTime_monotonicClock() {
        long runningTime = Long.parseLong(regularDeviceInfo.mp.getRunningTime());
        assertEquals(UtilsTime.monotonicTimeSeconds() - DeviceInfo.startTime, runningTime, 1);
    }

    @Test
    public void testGetOSVersion() {
        assertEquals(android.os.Build.VERSION.RELEASE, regularDeviceInfo.mp.getOSVersion());
    }

    @Test
    public void testGetDevice() {
        assertEquals(android.os.Build.MODEL, regularDeviceInfo.mp.getDevice());
    }

    @Test
    public void testGetResolution() {
        //the SDK's own metrics leave the display cutout out from API 30, so getRealMetrics can differ
        final DisplayMetrics metrics = UtilsDevice.getDisplayMetrics(TestUtils.getContext());
        Assert.assertTrue(metrics.widthPixels > 0);
        Assert.assertTrue(metrics.heightPixels > 0);
        assertEquals(metrics.widthPixels + "x" + metrics.heightPixels, regularDeviceInfo.mp.getResolution(TestUtils.getContext()));
    }

    @Test
    public void testGetResolution_getWindowManagerReturnsNull() {
        final Context mockContext = mock(Context.class);
        when(mockContext.getSystemService(Context.WINDOW_SERVICE)).thenReturn(null);
        assertEquals("", regularDeviceInfo.mp.getResolution(mockContext));
    }

    @Test
    public void testGetResolution_getDefaultDisplayReturnsNull() {
        // from API 30 the WindowManager is not read from a non-Activity context, so its display never is either
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R);
        final WindowManager mockWindowMgr = mock(WindowManager.class);
        when(mockWindowMgr.getDefaultDisplay()).thenReturn(null);
        final Context mockContext = mock(Context.class);
        when(mockContext.getSystemService(Context.WINDOW_SERVICE)).thenReturn(mockWindowMgr);
        assertEquals("", regularDeviceInfo.mp.getResolution(mockContext));
    }

    private Context mockContextForTestingDensity(final int density) {
        final DisplayMetrics metrics = new DisplayMetrics();
        metrics.densityDpi = density;
        final Resources mockResources = mock(Resources.class);
        when(mockResources.getDisplayMetrics()).thenReturn(metrics);
        final Context mockContext = mock(Context.class);
        when(mockContext.getResources()).thenReturn(mockResources);
        return mockContext;
    }

    @Test
    public void testGetDensity() {
        Context mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_LOW);
        assertEquals("LDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_MEDIUM);
        assertEquals("MDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_TV);
        assertEquals("TVDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_HIGH);
        assertEquals("HDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_XHIGH);
        assertEquals("XHDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_XXHIGH);
        assertEquals("XXHDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_XXXHIGH);
        assertEquals("XXXHDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_260);
        assertEquals("XHDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_280);
        assertEquals("XHDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_300);
        assertEquals("XHDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_340);
        assertEquals("XXHDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_360);
        assertEquals("XXHDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_400);
        assertEquals("XXHDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_420);
        assertEquals("XXHDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(DisplayMetrics.DENSITY_560);
        assertEquals("XXXHDPI", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(0);
        assertEquals("other", regularDeviceInfo.mp.getDensity(mockContext));
        mockContext = mockContextForTestingDensity(1_234_567_890);
        assertEquals("other", regularDeviceInfo.mp.getDensity(mockContext));
    }

    @Test
    public void testGetCarrier_nullTelephonyManager() {
        final Context mockContext = mock(Context.class);
        when(mockContext.getSystemService(Context.TELEPHONY_SERVICE)).thenReturn(null);
        assertEquals("", regularDeviceInfo.mp.getCarrier(mockContext));
    }

    @Test
    public void testGetCarrier_nullNetOperator() {
        final TelephonyManager mockTelephonyManager = mock(TelephonyManager.class);
        when(mockTelephonyManager.getNetworkOperatorName()).thenReturn(null);
        final Context mockContext = mock(Context.class);
        when(mockContext.getSystemService(Context.TELEPHONY_SERVICE)).thenReturn(mockTelephonyManager);
        assertEquals("", regularDeviceInfo.mp.getCarrier(mockContext));
    }

    @Test
    public void testGetCarrier_emptyNetOperator() {
        final TelephonyManager mockTelephonyManager = mock(TelephonyManager.class);
        when(mockTelephonyManager.getNetworkOperatorName()).thenReturn("");
        final Context mockContext = mock(Context.class);
        when(mockContext.getSystemService(Context.TELEPHONY_SERVICE)).thenReturn(mockTelephonyManager);
        assertEquals("", regularDeviceInfo.mp.getCarrier(mockContext));
    }

    @Test
    public void testGetCarrier() {
        final TelephonyManager mockTelephonyManager = mock(TelephonyManager.class);
        when(mockTelephonyManager.getNetworkOperatorName()).thenReturn("Verizon");
        final Context mockContext = mock(Context.class);
        when(mockContext.getSystemService(Context.TELEPHONY_SERVICE)).thenReturn(mockTelephonyManager);
        assertEquals("Verizon", regularDeviceInfo.mp.getCarrier(mockContext));
    }

    @Test
    public void testGetLocale() {
        final Locale defaultLocale = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("ab", "CD"));
            assertEquals("ab_CD", regularDeviceInfo.mp.getLocale());
        } finally {
            Locale.setDefault(defaultLocale);
        }
    }

    @Test
    public void testGetAppVersion() throws PackageManager.NameNotFoundException {
        final PackageInfo pkgInfo = new PackageInfo();
        pkgInfo.versionName = "42.0";
        final String fakePkgName = "i.like.chicken";
        final PackageManager mockPkgMgr = mock(PackageManager.class);
        when(mockPkgMgr.getPackageInfo(fakePkgName, 0)).thenReturn(pkgInfo);
        final Context mockContext = mock(Context.class);
        when(mockContext.getPackageName()).thenReturn(fakePkgName);
        when(mockContext.getPackageManager()).thenReturn(mockPkgMgr);
        assertEquals("42.0", regularDeviceInfo.mp.getAppVersion(mockContext));
    }

    @Test
    public void testGetAppVersion_pkgManagerThrows() throws PackageManager.NameNotFoundException {
        final String fakePkgName = "i.like.chicken";
        final PackageManager mockPkgMgr = mock(PackageManager.class);
        when(mockPkgMgr.getPackageInfo(fakePkgName, 0)).thenThrow(new PackageManager.NameNotFoundException());
        final Context mockContext = mock(Context.class);
        when(mockContext.getPackageName()).thenReturn(fakePkgName);
        when(mockContext.getPackageManager()).thenReturn(mockPkgMgr);
        assertEquals("1.0", regularDeviceInfo.mp.getAppVersion(mockContext));
    }

    @Test
    public void testGetMetrics() throws UnsupportedEncodingException, JSONException {
        final JSONObject json = new JSONObject();
        json.put("_device", regularDeviceInfo.mp.getDevice());
        json.put("_os", regularDeviceInfo.mp.getOS());
        json.put("_os_version", regularDeviceInfo.mp.getOSVersion());
        if (!"".equals(regularDeviceInfo.mp.getCarrier(TestUtils.getContext()))) { // ensure tests pass on non-cellular devices
            json.put("_carrier", regularDeviceInfo.mp.getCarrier(TestUtils.getContext()));
        }
        if (!"".equals(regularDeviceInfo.mp.getStore(TestUtils.getContext()))) { // ensure tests pass whether or not the device reports an installer
            json.put("_store", regularDeviceInfo.mp.getStore(TestUtils.getContext()));
        }
        json.put("_resolution", regularDeviceInfo.mp.getResolution(TestUtils.getContext()));
        json.put("_density", regularDeviceInfo.mp.getDensity(TestUtils.getContext()));
        json.put("_locale", regularDeviceInfo.mp.getLocale());
        json.put("_app_version", regularDeviceInfo.mp.getAppVersion(TestUtils.getContext()));
        json.put("_manufacturer", regularDeviceInfo.mp.getManufacturer());
        json.put("_has_hinge", regularDeviceInfo.mp.hasHinge(TestUtils.getContext()));
        json.put("_device_type", regularDeviceInfo.mp.getDeviceType(TestUtils.getContext()));

        String calculatedMetrics = URLDecoder.decode(regularDeviceInfo.getMetrics(TestUtils.getContext(), null, new ModuleLog()), "UTF-8");
        final JSONObject calculatedJSON = new JSONObject(calculatedMetrics);
        TestUtils.bothJSONObjEqual(json, calculatedJSON);
    }

    @Test
    public void testGetMetricsWithOverride() throws UnsupportedEncodingException, JSONException {
        Map<String, String> metricOverride = new HashMap<>();
        metricOverride.put("123", "bb");
        metricOverride.put("456", "cc");
        metricOverride.put("Test", "aa");

        final JSONObject json = new JSONObject();
        json.put("_device", regularDeviceInfo.mp.getDevice());
        json.put("_os", regularDeviceInfo.mp.getOS());
        json.put("_os_version", regularDeviceInfo.mp.getOSVersion());
        if (!"".equals(regularDeviceInfo.mp.getCarrier(TestUtils.getContext()))) { // ensure tests pass on non-cellular devices
            json.put("_carrier", regularDeviceInfo.mp.getCarrier(TestUtils.getContext()));
        }
        if (!"".equals(regularDeviceInfo.mp.getStore(TestUtils.getContext()))) { // ensure tests pass whether or not the device reports an installer
            json.put("_store", regularDeviceInfo.mp.getStore(TestUtils.getContext()));
        }
        json.put("_resolution", regularDeviceInfo.mp.getResolution(TestUtils.getContext()));
        json.put("_density", regularDeviceInfo.mp.getDensity(TestUtils.getContext()));
        json.put("_locale", regularDeviceInfo.mp.getLocale());
        json.put("_app_version", regularDeviceInfo.mp.getAppVersion(TestUtils.getContext()));
        json.put("_manufacturer", regularDeviceInfo.mp.getManufacturer());
        json.put("_device_type", regularDeviceInfo.mp.getDeviceType(TestUtils.getContext()));
        json.put("_has_hinge", regularDeviceInfo.mp.hasHinge(TestUtils.getContext()));
        json.put("123", "bb");
        json.put("456", "cc");
        json.put("Test", "aa");

        String calculatedMetrics = URLDecoder.decode(regularDeviceInfo.getMetrics(TestUtils.getContext(), metricOverride, new ModuleLog()), "UTF-8");
        final JSONObject calculatedJSON = new JSONObject(calculatedMetrics);
        TestUtils.bothJSONObjEqual(json, calculatedJSON);
    }

    @Test
    public void testGetMetricsWithOverride_2() throws UnsupportedEncodingException, JSONException {
        Map<String, String> metricOverride = new HashMap<>();
        metricOverride.put("_device", "a1");
        metricOverride.put("_os", "b2");
        metricOverride.put("_os_version", "c3");
        metricOverride.put("_carrier", "d1");
        metricOverride.put("_resolution", "d2");
        metricOverride.put("_density", "d3");
        metricOverride.put("_locale", "d4");
        metricOverride.put("_app_version", "d5");
        metricOverride.put("asd", "123");

        final JSONObject json = new JSONObject();
        json.put("_device", "a1");
        json.put("_os", "b2");
        json.put("_os_version", "c3");
        json.put("_carrier", "d1");
        json.put("_resolution", "d2");
        json.put("_density", "d3");
        json.put("_locale", "d4");
        json.put("_app_version", "d5");
        json.put("_manufacturer", regularDeviceInfo.mp.getManufacturer());
        json.put("_has_hinge", regularDeviceInfo.mp.hasHinge(TestUtils.getContext()));
        json.put("_device_type", regularDeviceInfo.mp.getDeviceType(TestUtils.getContext()));
        if (!"".equals(regularDeviceInfo.mp.getStore(TestUtils.getContext()))) { // ensure tests pass whether or not the device reports an installer
            json.put("_store", regularDeviceInfo.mp.getStore(TestUtils.getContext()));
        }
        json.put("asd", "123");

        String calculatedMetrics = URLDecoder.decode(regularDeviceInfo.getMetrics(TestUtils.getContext(), metricOverride, new ModuleLog()), "UTF-8");
        final JSONObject calculatedJSON = new JSONObject(calculatedMetrics);
        TestUtils.bothJSONObjEqual(json, calculatedJSON);
    }

    // MetricProvider override tests

    @Test
    public void testMetricProviderOverride_fullOverride() {
        MockedMetricProvider override = new MockedMetricProvider();
        DeviceInfo deviceInfo = new DeviceInfo(override);

        assertEquals("A", deviceInfo.mp.getOS());
        assertEquals("B", deviceInfo.mp.getOSVersion());
        assertEquals("C", deviceInfo.mp.getDevice());
        assertEquals("D", deviceInfo.mp.getManufacturer());
        assertEquals("E", deviceInfo.mp.getResolution(TestUtils.getContext()));
        assertEquals("F", deviceInfo.mp.getDensity(TestUtils.getContext()));
        assertEquals("G", deviceInfo.mp.getCarrier(TestUtils.getContext()));
        assertEquals("66", deviceInfo.mp.getTimezoneOffset());
        assertEquals("H", deviceInfo.mp.getLocale());
        assertEquals(Countly.DEFAULT_APP_VERSION, deviceInfo.mp.getAppVersion(TestUtils.getContext()));
        assertEquals("J", deviceInfo.mp.getStore(TestUtils.getContext()));
        assertEquals("K", deviceInfo.mp.getDeviceType(TestUtils.getContext()));
        assertEquals("42", deviceInfo.mp.getTotalRAM());
        assertEquals("12", deviceInfo.mp.getRamCurrent(TestUtils.getContext()));
        assertEquals("48", deviceInfo.mp.getRamTotal());
        assertEquals("N", deviceInfo.mp.getCpu());
        assertEquals("O", deviceInfo.mp.getOpenGL(TestUtils.getContext()));
        assertEquals("6", deviceInfo.mp.getBatteryLevel(TestUtils.getContext()));
        assertEquals("S", deviceInfo.mp.getOrientation(TestUtils.getContext()));
        assertEquals("T", deviceInfo.mp.isRooted());
        assertEquals("U", deviceInfo.mp.isOnline(TestUtils.getContext()));
        assertEquals("V", deviceInfo.mp.isMuted(TestUtils.getContext()));
        assertEquals("Z", deviceInfo.mp.hasHinge(TestUtils.getContext()));
        assertEquals("88", deviceInfo.mp.getRunningTime());

        DiskMetric diskMetric = deviceInfo.mp.getDiskSpaces(TestUtils.getContext());
        assertEquals("45", diskMetric.totalMb);
        assertEquals("23", diskMetric.usedMb);
    }

    @Test
    public void testMetricProviderOverride_partialOverride() {
        MetricProvider partial = new MetricProvider() {
            @Override public String getOS() { return "CustomOS"; }
            @Override public String getDevice() { return "CustomDevice"; }
        };
        DeviceInfo deviceInfo = new DeviceInfo(partial);

        // overridden values
        assertEquals("CustomOS", deviceInfo.mp.getOS());
        assertEquals("CustomDevice", deviceInfo.mp.getDevice());

        // non-overridden values should fall back to SDK defaults
        assertEquals(android.os.Build.VERSION.RELEASE, deviceInfo.mp.getOSVersion());
        assertEquals(android.os.Build.MODEL, regularDeviceInfo.mp.getDevice());
        assertEquals(android.os.Build.MANUFACTURER, deviceInfo.mp.getManufacturer());
        assertNotNull(deviceInfo.mp.getLocale());
        assertNotNull(deviceInfo.mp.getTimezoneOffset());
        assertNotNull(deviceInfo.mp.getAppVersion(TestUtils.getContext()));
    }

    @Test
    public void testMetricProviderOverride_nullOverride() {
        DeviceInfo deviceInfo = new DeviceInfo(null);

        // all values should be SDK defaults, no crash
        assertEquals("Android", deviceInfo.mp.getOS());
        assertEquals(android.os.Build.VERSION.RELEASE, deviceInfo.mp.getOSVersion());
        assertEquals(android.os.Build.MODEL, deviceInfo.mp.getDevice());
        assertEquals(android.os.Build.MANUFACTURER, deviceInfo.mp.getManufacturer());
        assertNotNull(deviceInfo.mp.getLocale());
        assertNotNull(deviceInfo.mp.getTimezoneOffset());
    }

    @Test
    public void testMetricProviderOverride_emptyOverride() {
        MetricProvider emptyOverride = new MetricProvider() {};
        DeviceInfo deviceInfo = new DeviceInfo(emptyOverride);

        // empty override should behave same as null override
        assertEquals("Android", deviceInfo.mp.getOS());
        assertEquals(android.os.Build.VERSION.RELEASE, deviceInfo.mp.getOSVersion());
        assertEquals(android.os.Build.MODEL, deviceInfo.mp.getDevice());
        assertNotNull(deviceInfo.mp.getLocale());
    }

    @Test
    public void testMetricProviderOverride_diskSpacesOverride() {
        MetricProvider diskOverride = new MetricProvider() {
            @Override public DiskMetric getDiskSpaces(Context context) {
                return new DiskMetric("100", "50");
            }
        };
        DeviceInfo deviceInfo = new DeviceInfo(diskOverride);

        DiskMetric diskMetric = deviceInfo.mp.getDiskSpaces(TestUtils.getContext());
        assertEquals("100", diskMetric.totalMb);
        assertEquals("50", diskMetric.usedMb);

        // other metrics should be defaults
        assertEquals("Android", deviceInfo.mp.getOS());
    }

    @Test
    public void testMetricProviderOverride_timezoneAndRamOverride() {
        MetricProvider override = new MetricProvider() {
            @Override public String getTimezoneOffset() { return "120"; }
            @Override public String getTotalRAM() { return "8192"; }
            @Override public String getRamTotal() { return "8192"; }
            @Override public String getRamCurrent(Context context) { return "4096"; }
        };
        DeviceInfo deviceInfo = new DeviceInfo(override);

        assertEquals("120", deviceInfo.mp.getTimezoneOffset());
        assertEquals("8192", deviceInfo.mp.getTotalRAM());
        assertEquals("8192", deviceInfo.mp.getRamTotal());
        assertEquals("4096", deviceInfo.mp.getRamCurrent(TestUtils.getContext()));
    }

    @Test
    public void testMetricProviderOverride_metricsJson() throws UnsupportedEncodingException, JSONException {
        MetricProvider partial = new MetricProvider() {
            @Override public String getOS() { return "CustomOS"; }
            @Override public String getDevice() { return "CustomDevice"; }
            @Override public String getManufacturer() { return "CustomMfg"; }
        };
        DeviceInfo deviceInfo = new DeviceInfo(partial);

        String calculatedMetrics = URLDecoder.decode(deviceInfo.getMetrics(TestUtils.getContext(), null, new ModuleLog()), "UTF-8");
        JSONObject json = new JSONObject(calculatedMetrics);

        assertEquals("CustomOS", json.getString("_os"));
        assertEquals("CustomDevice", json.getString("_device"));
        assertEquals("CustomMfg", json.getString("_manufacturer"));
        // non-overridden should still be present with defaults
        assertEquals(android.os.Build.VERSION.RELEASE, json.getString("_os_version"));
    }

    /**
     * The metrics JSON that getMetrics builds from MockedMetricProvider, without the store
     */
    private JSONObject mockedProviderMetricsWithoutStore() throws JSONException {
        final JSONObject json = new JSONObject();
        json.put("_device", "C");
        json.put("_os", "A");
        json.put("_os_version", "B");
        json.put("_resolution", "E");
        json.put("_app_version", Countly.DEFAULT_APP_VERSION);
        json.put("_manufacturer", "D");
        json.put("_has_hinge", "Z");
        json.put("_carrier", "G");
        json.put("_density", "F");
        json.put("_locale", "H");
        json.put("_device_type", "K");
        return json;
    }

    /**
     * A context whose package manager reports the given installer package for this app
     */
    private Context mockContextWithInstaller(final String installer) {
        final PackageManager mockPkgMgr = mock(PackageManager.class);
        when(mockPkgMgr.getInstallerPackageName("i.like.chicken")).thenReturn(installer);
        final Context mockContext = mock(Context.class);
        when(mockContext.getPackageName()).thenReturn("i.like.chicken");
        when(mockContext.getPackageManager()).thenReturn(mockPkgMgr);
        return mockContext;
    }

    /**
     * MockedMetricProvider with the given store
     */
    private MetricProvider providerWithStore(final String store) {
        return new MockedMetricProvider() {
            @Override public String getStore(Context context) {
                return store;
            }
        };
    }

    /**
     * The decoded metrics JSON that the given DeviceInfo builds for a session request
     */
    private JSONObject metricsJson(final DeviceInfo deviceInfo, final Context context) throws UnsupportedEncodingException, JSONException {
        return new JSONObject(URLDecoder.decode(deviceInfo.getMetrics(context, null, new ModuleLog()), "UTF-8"));
    }

    /**
     * The store the metric provider returns is sent as "_store", also when the app has an installer package
     */
    @Test
    public void getMetrics_storeFromProvider() throws UnsupportedEncodingException, JSONException {
        final JSONObject expected = mockedProviderMetricsWithoutStore();
        expected.put("_store", "J");

        TestUtils.bothJSONObjEqual(expected, metricsJson(new DeviceInfo(new MockedMetricProvider()), mockContextWithInstaller("com.android.vending")));
    }

    /**
     * An empty store from the metric provider leaves "_store" out of the metrics, also when the app has an installer package
     */
    @Test
    public void getMetrics_emptyStore_storeAbsent() throws UnsupportedEncodingException, JSONException {
        final DeviceInfo deviceInfo = new DeviceInfo(providerWithStore(""));

        final JSONObject metrics = metricsJson(deviceInfo, mockContextWithInstaller("com.android.vending"));
        TestUtils.bothJSONObjEqual(mockedProviderMetricsWithoutStore(), metrics);
    }

    /**
     * When the metric provider returns no store, the installer package of the app is sent as "_store"
     */
    @Test
    public void getMetrics_nullStore_installerFromPackageManager() throws UnsupportedEncodingException, JSONException {
        final DeviceInfo deviceInfo = new DeviceInfo(providerWithStore(null));
        final JSONObject expected = mockedProviderMetricsWithoutStore();
        expected.put("_store", "com.android.vending");

        TestUtils.bothJSONObjEqual(expected, metricsJson(deviceInfo, mockContextWithInstaller("com.android.vending")));
    }

    /**
     * When neither the metric provider nor the package manager knows the store, "_store" is left out
     */
    @Test
    public void getMetrics_nullStoreAndNoInstaller_storeAbsent() throws UnsupportedEncodingException, JSONException {
        final DeviceInfo deviceInfo = new DeviceInfo(providerWithStore(null));

        final JSONObject metrics = metricsJson(deviceInfo, mockContextWithInstaller(null));
        TestUtils.bothJSONObjEqual(mockedProviderMetricsWithoutStore(), metrics);
    }

    @Test
    public void getAppVersionWithOverride() {
        Map<String, String> metricOverride = new HashMap<>();
        metricOverride.put("_app_version", "d5");
        Assert.assertNotNull(regularDeviceInfo.getAppVersionWithOverride(TestUtils.getContext(), null));

        assertEquals("d5", regularDeviceInfo.getAppVersionWithOverride(TestUtils.getContext(), metricOverride));

        metricOverride.put("_app_version", null);
        Assert.assertNotNull(regularDeviceInfo.getAppVersionWithOverride(TestUtils.getContext(), metricOverride));

        metricOverride.put("_app_version", "");
        assertEquals("", regularDeviceInfo.getAppVersionWithOverride(TestUtils.getContext(), metricOverride));
    }
}
