package ly.count.android.sdk.otel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sends what waits in the queues, on one background thread: after the scheduled delay, at once when a batch is full, and
 * when asked to. A request that can succeed later keeps its entries and is sent again after a growing wait, or after the
 * wait the server asks for. Nothing runs while nothing waits.
 */
final class Delivery {

    /** What may happen to the waiting entries now. */
    enum Permission {
        /** They may be sent. */
        SEND,
        /** They have to wait, because the server turned requests off or the device has no ID yet. */
        WAIT,
        /** They may not be sent any more. */
        DROP
    }

    /** What the delivery asks the engine. */
    interface Source {
        /** @return what may happen to the waiting entries; asked again before every request */
        @NonNull Permission permission();

        /**
         * Puts the metrics recorded since the last call into their queue.
         *
         * @param now true to do it even when the last time was less than a minute ago
         */
        void collectMetrics(boolean now);

        /** Throws away everything that was recorded and not sent. */
        void discard();

        /** @return true while metrics have to be collected at some later time */
        boolean awaitsMetrics();
    }

    private static final long FIRST_RETRY_MS = 1_000;
    private static final long LONGEST_RETRY_MS = 60_000;
    private static final int MOST_DOUBLINGS = 6;

    @NonNull private final List<SignalQueue<?>> queues;
    @NonNull private final OtlpTransport transport;
    @NonNull private final Source source;
    private final int maxBatchSize;
    private final long scheduledDelayMs;
    @NonNull private final ScheduledThreadPoolExecutor worker;
    @Nullable private volatile Thread workerThread = null;
    private volatile boolean stopped = false;

    private final AtomicBoolean timerSet = new AtomicBoolean(false);
    private final AtomicBoolean fullBatchAsked = new AtomicBoolean(false);

    // written only on the worker
    private volatile boolean waiting = false;
    // used only on the worker
    private int failuresInARow = 0;
    private long notBeforeNanos = 0;
    private boolean serverAskedToWait = false;

    /**
     * @param transport sends the requests
     * @param source tells whether telemetry may be sent
     * @param maxBatchSize how many entries a request carries at most
     * @param scheduledDelayMs how long an entry waits for others
     * @param queues what to send, in this order
     */
    Delivery(@NonNull OtlpTransport transport, @NonNull Source source, int maxBatchSize, long scheduledDelayMs, @NonNull SignalQueue<?>... queues) {
        this.transport = transport;
        this.source = source;
        this.maxBatchSize = maxBatchSize;
        this.scheduledDelayMs = scheduledDelayMs;
        this.queues = Collections.unmodifiableList(Arrays.asList(queues));
        worker = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "CountlyOtel");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            workerThread = thread;
            return thread;
        });
    }

    /**
     * Makes sure that what was just recorded is sent.
     *
     * @param waitingInQueue how many entries wait in the queue it went to
     */
    void onRecorded(int waitingInQueue) {
        if (waitingInQueue >= maxBatchSize && !waiting && fullBatchAsked.compareAndSet(false, true)) {
            execute(() -> {
                fullBatchAsked.set(false);
                deliver(queues);
            });
        }
        setTimer(scheduledDelayMs);
    }

    /** Sends everything now, without waiting for the caller. A wait the server asked for still counts. */
    void flush() {
        execute(() -> flushOnWorker(null));
    }

    /**
     * Sends everything now and waits for it, for a process that is about to end.
     *
     * @param timeoutMs how long to wait at most
     * @param first the queue to send before the others, as the time may not be enough for all, or null
     */
    void flushAndWait(long timeoutMs, @Nullable SignalQueue<?> first) {
        if (Thread.currentThread().equals(workerThread)) {
            return;
        }
        CountDownLatch done = new CountDownLatch(1);
        boolean started = execute(() -> {
            try {
                flushOnWorker(first);
            } finally {
                done.countDown();
            }
        });
        try {
            if (started && !done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                OtelLog.w("[Delivery] flushAndWait, not everything was sent in " + timeoutMs + " ms");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Runs a task on the delivery's thread, after the tasks already there.
     *
     * @param task what to run
     * @return false when telemetry is shut down and the task will not run
     */
    boolean execute(@NonNull Runnable task) {
        if (stopped) {
            return false;
        }
        try {
            worker.execute(() -> runSafely(task));
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    /** Sends everything one last time and then ends the thread. Does not wait for it. */
    void shutdown() {
        execute(() -> {
            try {
                flushOnWorker(null);
            } finally {
                source.discard();
                worker.shutdownNow();
            }
        });
        stopped = true;
    }

    /**
     * Collects the metrics and sends everything, without the wait after a failure unless the server asked for it.
     *
     * @param first the queue to send before the metrics are collected, or null
     */
    private void flushOnWorker(@Nullable SignalQueue<?> first) {
        if (!serverAskedToWait) {
            waiting = false;
        }
        if (first != null) {
            deliver(Collections.singletonList(first));
        }
        source.collectMetrics(true);
        deliver(queues);
    }

    /**
     * Plans the next run, unless one is planned already.
     *
     * @param delayMs when to run, in milliseconds from now
     */
    private void setTimer(long delayMs) {
        if (stopped || !timerSet.compareAndSet(false, true)) {
            return;
        }
        try {
            worker.schedule(() -> runSafely(() -> {
                timerSet.set(false);
                source.collectMetrics(false);
                deliver(queues);
            }), delayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            OtelLog.d("[Delivery] setTimer, telemetry is shut down");
        }
    }

    /**
     * Sends the entries of queues until they are empty or a request has to wait.
     *
     * @param toSend the queues, in this order
     */
    private void deliver(@NonNull List<SignalQueue<?>> toSend) {
        Permission permission = source.permission();
        if (permission == Permission.SEND) {
            long waitNanos = notBeforeNanos - System.nanoTime();
            if (waiting && waitNanos > 0) {
                setTimer(Math.min(scheduledDelayMs, TimeUnit.NANOSECONDS.toMillis(waitNanos) + 1));
                return;
            }
            for (SignalQueue<?> queue : toSend) {
                if (!deliver(queue)) {
                    break;
                }
            }
        } else if (permission == Permission.DROP) {
            source.discard();
        }
        if (source.awaitsMetrics() || hasWaitingEntries()) {
            setTimer(scheduledDelayMs);
        }
    }

    /**
     * Sends one queue.
     *
     * @param queue the queue
     * @return false when sending has to stop for now
     */
    private <T extends StampedData<?>> boolean deliver(@NonNull SignalQueue<T> queue) {
        long dropped = queue.takeDroppedCount();
        if (dropped > 0) {
            OtelLog.w("[Delivery] deliver, dropped the " + dropped + " oldest " + queue.signal.entries + ", as more than the queue holds were waiting");
        }
        while (true) {
            SignalQueue.Batch<T> batch = queue.take(maxBatchSize);
            if (batch.entries.isEmpty()) {
                return true;
            }
            Permission permission = source.permission();
            if (permission != Permission.SEND) {
                queue.putBack(batch);
                if (permission == Permission.DROP) {
                    source.discard();
                }
                return false;
            }
            byte[] body;
            try {
                body = queue.encoder.encode(batch.entries);
            } catch (Exception e) {
                OtelLog.e("[Delivery] deliver, dropped " + batch.entries.size() + " " + queue.signal.entries + " that could not be encoded: " + e);
                continue;
            }
            TransportResult result = transport.send(queue.signal, body);
            String what = batch.entries.size() + " " + queue.signal.entries;
            switch (result.kind) {
                case ACCEPTED:
                    waiting = false;
                    failuresInARow = 0;
                    if (result.detail.isEmpty()) {
                        OtelLog.d("[Delivery] deliver, sent " + what);
                    } else {
                        OtelLog.w("[Delivery] deliver, sent " + what + ", " + result.detail);
                    }
                    break;
                case REJECTED:
                    waiting = false;
                    failuresInARow = 0;
                    OtelLog.w("[Delivery] deliver, dropped " + what + " the server did not take: " + result.detail);
                    break;
                default:
                    queue.putBack(batch);
                    waitBeforeRetry(result);
                    OtelLog.d("[Delivery] deliver, keeping " + what + " to send them again: " + result.detail);
                    return false;
            }
        }
    }

    /**
     * Sets how long sending waits after a failure.
     *
     * @param result the failed request's result
     */
    private void waitBeforeRetry(@NonNull TransportResult result) {
        long waitMs = result.retryAfterMs;
        serverAskedToWait = waitMs > 0;
        if (!serverAskedToWait) {
            long longest = Math.min(LONGEST_RETRY_MS, FIRST_RETRY_MS << Math.min(failuresInARow, MOST_DOUBLINGS));
            // half of the wait is random, so that devices that failed together do not come back together
            waitMs = longest / 2 + (long) (Math.random() * longest / 2);
        }
        failuresInARow++;
        waiting = true;
        notBeforeNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs);
    }

    /** @return true while any queue has entries */
    private boolean hasWaitingEntries() {
        for (SignalQueue<?> queue : queues) {
            if (queue.size() > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Runs a task so that a failure cannot end the process: an exception that leaves a thread does on Android.
     *
     * @param task what to run
     */
    private static void runSafely(@NonNull Runnable task) {
        try {
            task.run();
        } catch (Throwable t) {
            OtelLog.e("[Delivery] runSafely, telemetry work failed: " + t);
        }
    }
}
