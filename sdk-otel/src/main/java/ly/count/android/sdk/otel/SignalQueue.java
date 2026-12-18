package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * The entries of one signal that wait to be sent, oldest first. When it is full, the oldest entry makes room for the new
 * one. Entries whose consent was withdrawn are never given out.
 *
 * @param <T> the entries' type
 */
final class SignalQueue<T extends StampedData<?>> {

    /** Turns entries into the body of a request. */
    interface Encoder<T> {
        /**
         * @param entries what to encode
         * @return the request's body
         * @throws Exception when they cannot be encoded
         */
        @NonNull byte[] encode(@NonNull List<T> entries) throws Exception;
    }

    @NonNull final Signal signal;
    @NonNull final Encoder<T> encoder;
    private final int maxSize;
    private final ArrayDeque<T> entries = new ArrayDeque<>();
    private long dropped = 0;
    private int clears = 0;

    /**
     * @param signal the signal of the entries
     * @param maxSize how many entries wait at most
     * @param encoder makes the request bodies
     */
    SignalQueue(@NonNull Signal signal, int maxSize, @NonNull Encoder<T> encoder) {
        this.signal = signal;
        this.maxSize = maxSize;
        this.encoder = encoder;
    }

    /** Entries taken out to be sent, with what {@link #putBack(Batch)} needs to know. */
    static final class Batch<T extends StampedData<?>> {
        @NonNull final List<T> entries;
        private final int clears;

        /**
         * @param entries the entries, oldest first
         * @param clears how often the queue had been cleared when they were taken
         */
        private Batch(@NonNull List<T> entries, int clears) {
            this.entries = entries;
            this.clears = clears;
        }
    }

    /**
     * Adds an entry as the newest.
     *
     * @param entry the entry
     * @return how many entries wait now
     */
    synchronized int add(@NonNull T entry) {
        entries.addLast(entry);
        dropOverflow();
        return entries.size();
    }

    /**
     * Takes the oldest entries out.
     *
     * @param count how many at most
     * @return the entries, oldest first
     */
    @NonNull synchronized Batch<T> take(int count) {
        List<T> taken = new ArrayList<>(Math.min(count, entries.size()));
        while (taken.size() < count && !entries.isEmpty()) {
            T entry = entries.pollFirst();
            if (!entry.stamp.period.isWithdrawn()) {
                taken.add(entry);
            }
        }
        return new Batch<>(taken, clears);
    }

    /**
     * Returns entries that could not be sent to their place as the oldest, unless the queue was cleared since they were
     * taken.
     *
     * @param batch what {@link #take(int)} gave
     */
    synchronized void putBack(@NonNull Batch<T> batch) {
        if (batch.clears != clears) {
            return;
        }
        for (int i = batch.entries.size() - 1; i >= 0; i--) {
            T entry = batch.entries.get(i);
            if (!entry.stamp.period.isWithdrawn()) {
                entries.addFirst(entry);
            }
        }
        dropOverflow();
    }

    /** Throws the entries away whose consent was withdrawn. */
    synchronized void removeWithdrawn() {
        for (Iterator<T> all = entries.iterator(); all.hasNext(); ) {
            if (all.next().stamp.period.isWithdrawn()) {
                all.remove();
            }
        }
    }

    /** Throws the waiting entries away. */
    synchronized void clear() {
        entries.clear();
        clears++;
    }

    /** @return how many entries wait */
    synchronized int size() {
        return entries.size();
    }

    /** @return how many entries were dropped because the queue was full, since the last call */
    synchronized long takeDroppedCount() {
        long count = dropped;
        dropped = 0;
        return count;
    }

    /** Drops the oldest entries that are too many, and counts them. */
    private void dropOverflow() {
        while (entries.size() > maxSize) {
            entries.pollFirst();
            dropped++;
        }
    }
}
