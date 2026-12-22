package ly.count.android.sdk.hub;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Process;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The hub identifies a caller by the user id the system attaches to the call, here the test app's own,
 * and never by anything the caller sends.
 */
@RunWith(AndroidJUnit4.class)
public class CallerVerifierTest {
    private static final String OTHER_CERTIFICATE = "0000000000000000000000000000000000000000000000000000000000000000";

    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    private CallerVerifier verifierFor(HubAllowedApp app) {
        Map<String, HubAllowedApp> allowed = new LinkedHashMap<>();
        allowed.put(app.packageName, app);
        return new CallerVerifier(context.getPackageManager(), allowed);
    }

    /**
     * A caller whose package is not among the allowed apps is not identified, so the hub refuses it.
     */
    @Test
    public void callerNotAllowed_isNotIdentified() {
        Assert.assertNull(verifierFor(new HubAllowedApp("com.example.other", "KEY")).resolve(Process.myUid()));
    }

    /**
     * A caller whose package is allowed is identified as that app.
     */
    @Test
    public void allowedCaller_isIdentified() {
        HubAllowedApp app = new HubAllowedApp(context.getPackageName(), "KEY");
        Assert.assertSame(app, verifierFor(app).resolve(Process.myUid()));
    }

    /**
     * An allowed package signed with another certificate than the pinned one is not identified, as when
     * another app is installed under an allowed package name.
     */
    @Test
    public void allowedPackageWithAnotherCertificate_isNotIdentified() {
        HubAllowedApp app = new HubAllowedApp(context.getPackageName(), "KEY").setSigningCertificateSha256(OTHER_CERTIFICATE);
        Assert.assertNull(verifierFor(app).resolve(Process.myUid()));
    }

    /**
     * An allowed package signed with the pinned certificate is identified.
     */
    @Test
    public void allowedPackageWithItsCertificate_isIdentified() throws Exception {
        HubAllowedApp app = new HubAllowedApp(context.getPackageName(), "KEY").setSigningCertificateSha256(ownCertificateSha256());
        Assert.assertSame(app, verifierFor(app).resolve(Process.myUid()));
    }

    /**
     * @return the SHA-256 digest of the test app's signing certificate, as hex
     */
    @SuppressWarnings("deprecation")
    private String ownCertificateSha256() throws Exception {
        PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNATURES);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(info.signatures[0].toByteArray());
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) {
            hex.append(String.format(Locale.ROOT, "%02x", b));
        }
        return hex.toString();
    }
}
