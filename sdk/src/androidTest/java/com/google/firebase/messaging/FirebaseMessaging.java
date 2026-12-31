package com.google.firebase.messaging;

import com.google.android.gms.tasks.Task;
import java.util.concurrent.CountDownLatch;

/**
 * Stands in for the Firebase class of the same name, which the SDK only reaches by name. The tasks it returns are the
 * real ones of Google Play services.
 */
public class FirebaseMessaging {
    private static volatile Task<String> tokenTask = null;
    private static volatile CountDownLatch asked = new CountDownLatch(1);

    /**
     * Sets what the next token requests get.
     *
     * @param task the task to return, or null to act like an app whose Firebase is not set up
     * @return a latch that opens once Firebase is asked
     */
    public static CountDownLatch respondWith(Task<String> task) {
        CountDownLatch latch = new CountDownLatch(1);
        asked = latch;
        tokenTask = task;
        return latch;
    }

    public static synchronized FirebaseMessaging getInstance() {
        if (tokenTask == null) {
            asked.countDown();
            throw new IllegalStateException("Default FirebaseApp is not initialized in this process");
        }
        return new FirebaseMessaging();
    }

    public Task<String> getToken() {
        asked.countDown();
        return tokenTask;
    }
}
