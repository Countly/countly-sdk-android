package ly.count.android.sdk.otel;

/**
 * The time in which one user's consent held. What was recorded in it may be sent until that user removes the consent, also
 * after another user has come.
 */
final class ConsentPeriod {

    private volatile boolean isWithdrawn = false;
    private volatile boolean hasRecords = false;

    /** Notes that something was recorded in it. */
    void onRecord() {
        hasRecords = true;
    }

    /** @return true when something was recorded in it */
    boolean hasRecords() {
        return hasRecords;
    }

    /** Ends the right to send what was recorded in it. */
    void withdraw() {
        isWithdrawn = true;
    }

    /** @return true when nothing of it may be sent any more */
    boolean isWithdrawn() {
        return isWithdrawn;
    }
}
