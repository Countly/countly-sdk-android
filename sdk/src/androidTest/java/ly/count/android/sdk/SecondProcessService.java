package ly.count.android.sdk;

import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Process;
import androidx.annotation.NonNull;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Assert;

/**
 * Runs in a second process of the app, as the manifest says, and starts the SDK there without any report of earlier runs. It is
 * bound once the SDK did its work and stopped again.
 */
public class SecondProcessService extends Service {
    private static final int LIMIT_IN_SECONDS = 30;

    /**
     * Starts the second process, waits until the SDK ran in it, and ends it.
     *
     * @param context to start it from
     */
    static void runOnce(@NonNull Context context) throws InterruptedException {
        CountDownLatch bound = new CountDownLatch(1);
        ServiceConnection connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                bound.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
            }
        };
        Assert.assertTrue(context.bindService(new Intent(context, SecondProcessService.class), connection, Context.BIND_AUTO_CREATE));
        try {
            Assert.assertTrue("the second process did not start the SDK", bound.await(LIMIT_IN_SECONDS, TimeUnit.SECONDS));
        } finally {
            context.unbindService(connection);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        Countly countly = new Countly();
        countly.init(new CountlyConfig(getApplicationContext(), TestUtils.commonAppKey, TestUtils.commonURL).setDeviceId(TestUtils.commonDeviceId));
        try {
            Utils.runInBackground((Callable<Void>) () -> null).get(LIMIT_IN_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        countly.stop();
        getSharedPreferences("COUNTLY_STORE", Context.MODE_PRIVATE).edit().commit();
        return new Binder();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Process.killProcess(Process.myPid());
    }
}
