package ly.count.android.sdk;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.annotation.Nullable;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Counts the storage work the SDK does through the SharedPreferences of a wrapped context: how many edits it saves and how
 * many bytes they hold. Byte counts read every run of digits as one character, so timestamps, hours and durations do not
 * change them from run to run while a new field or a rewritten queue does. It also counts the immediate requests the SDK
 * sends outside its request queue, such as the behavior settings fetch and the health check, that a server answers.
 * <p>
 * Only storage reached through the config's context is counted, which is CountlyStore's. The preferences of a generated
 * device ID go through the application context, which has to stay the real Application for lifecycle callbacks, so
 * their writes are not counted; the request scenarios use a fixed device ID.
 */
final class WorkCounter {

    final AtomicInteger writes = new AtomicInteger();
    final AtomicLong bytesWritten = new AtomicLong();
    final AtomicInteger answeredImmediateRequests = new AtomicInteger();

    /**
     * A context whose SharedPreferences report to this counter. The application context it hands out stays the real one,
     * so lifecycle callbacks keep working.
     *
     * @param base the context to wrap
     * @return the counting context
     */
    Context wrap(Context base) {
        return new ContextWrapper(base) {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                return new CountingPreferences(super.getSharedPreferences(name, mode));
            }
        };
    }

    /**
     * An immediate request generator that passes every request to the SDK's own request makers, so the requests still go
     * out as they would without the counter, and counts those a server answered.
     *
     * @return the counting generator
     */
    ImmediateRequestGenerator immediateRequestGenerator() {
        return new ImmediateRequestGenerator() {
            @Override
            public ImmediateRequestI CreateImmediateRequestMaker() {
                return counted(new ImmediateRequestMaker());
            }

            @Override
            public ImmediateRequestI CreatePreflightRequestMaker() {
                return counted(new PreflightRequestMaker());
            }
        };
    }

    /**
     * A request maker that hands each request to the real maker and counts it when the answer arrives; a failed request
     * gets no answer.
     *
     * @param maker the real maker
     * @return the counting maker
     */
    private ImmediateRequestI counted(ImmediateRequestI maker) {
        return (requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, callback, log) -> maker.doWork(requestData, customEndpoint, cp, requestShouldBeDelayed, networkingIsEnabled, response -> {
            if (response != null) {
                answeredImmediateRequests.incrementAndGet();
            }
            callback.callback(response);
        }, log);
    }

    /**
     * The size of a stored text in bytes, with every run of digits counted as one byte.
     *
     * @param text stored text, may be null
     * @return normalized size
     */
    static long normalizedBytes(@Nullable String text) {
        if (text == null) {
            return 0;
        }
        long size = 0;
        boolean inDigits = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean digit = c >= '0' && c <= '9';
            if (!digit || !inDigits) {
                size += c < 0x80 ? 1 : (c < 0x800 ? 2 : 3);
            }
            inDigits = digit;
        }
        return size;
    }

    /**
     * SharedPreferences that pass every call through and count the edits saved on them.
     */
    private final class CountingPreferences implements SharedPreferences {
        private final SharedPreferences inner;

        /**
         * @param inner the real preferences
         */
        CountingPreferences(SharedPreferences inner) {
            this.inner = inner;
        }

        @Override
        public Map<String, ?> getAll() {
            return inner.getAll();
        }

        @Nullable
        @Override
        public String getString(String key, @Nullable String defValue) {
            return inner.getString(key, defValue);
        }

        @Nullable
        @Override
        public Set<String> getStringSet(String key, @Nullable Set<String> defValues) {
            return inner.getStringSet(key, defValues);
        }

        @Override
        public int getInt(String key, int defValue) {
            return inner.getInt(key, defValue);
        }

        @Override
        public long getLong(String key, long defValue) {
            return inner.getLong(key, defValue);
        }

        @Override
        public float getFloat(String key, float defValue) {
            return inner.getFloat(key, defValue);
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            return inner.getBoolean(key, defValue);
        }

        @Override
        public boolean contains(String key) {
            return inner.contains(key);
        }

        @Override
        public Editor edit() {
            return new CountingEditor(inner.edit());
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
            inner.registerOnSharedPreferenceChangeListener(listener);
        }

        @Override
        public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
            inner.unregisterOnSharedPreferenceChangeListener(listener);
        }
    }

    /**
     * An editor that adds up the size of what is put into it and counts one write when it is applied or committed.
     */
    private final class CountingEditor implements SharedPreferences.Editor {
        private final SharedPreferences.Editor inner;
        private long pending;

        /**
         * @param inner the real editor
         */
        CountingEditor(SharedPreferences.Editor inner) {
            this.inner = inner;
        }

        /**
         * Adds the size of one put to the pending write.
         *
         * @param key stored key
         * @param value stored value as text
         * @return this editor
         */
        private SharedPreferences.Editor put(String key, @Nullable String value) {
            pending += normalizedBytes(key) + normalizedBytes(value);
            return this;
        }

        /**
         * Counts the pending write once it is saved.
         */
        private void saved() {
            writes.incrementAndGet();
            bytesWritten.addAndGet(pending);
            pending = 0;
        }

        @Override
        public SharedPreferences.Editor putString(String key, @Nullable String value) {
            inner.putString(key, value);
            return put(key, value);
        }

        @Override
        public SharedPreferences.Editor putStringSet(String key, @Nullable Set<String> values) {
            inner.putStringSet(key, values);
            if (values == null) {
                return put(key, null);
            }
            StringBuilder joined = new StringBuilder();
            for (String value : values) {
                joined.append(value);
            }
            return put(key, joined.toString());
        }

        @Override
        public SharedPreferences.Editor putInt(String key, int value) {
            inner.putInt(key, value);
            return put(key, String.valueOf(value));
        }

        @Override
        public SharedPreferences.Editor putLong(String key, long value) {
            inner.putLong(key, value);
            return put(key, String.valueOf(value));
        }

        @Override
        public SharedPreferences.Editor putFloat(String key, float value) {
            inner.putFloat(key, value);
            return put(key, String.valueOf(value));
        }

        @Override
        public SharedPreferences.Editor putBoolean(String key, boolean value) {
            inner.putBoolean(key, value);
            return put(key, String.valueOf(value));
        }

        @Override
        public SharedPreferences.Editor remove(String key) {
            inner.remove(key);
            return put(key, null);
        }

        @Override
        public SharedPreferences.Editor clear() {
            inner.clear();
            return this;
        }

        @Override
        public boolean commit() {
            saved();
            return inner.commit();
        }

        @Override
        public void apply() {
            saved();
            inner.apply();
        }
    }
}
