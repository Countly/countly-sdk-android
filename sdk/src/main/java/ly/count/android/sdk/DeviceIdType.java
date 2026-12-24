package ly.count.android.sdk;

/**
 * Enum used throughout Countly which controls what kind of ID Countly should use.
 */
public enum DeviceIdType {
    DEVELOPER_SUPPLIED(0),//custom value provided by the developer
    OPEN_UDID(1),//OPEN_UDID generated UDID
    TEMPORARY_ID(2);//temporary device ID mode

    /**
     * The value of the "t" parameter that a request filed under an ID of this type carries
     */
    final int requestValue;

    DeviceIdType(int requestValue) {
        this.requestValue = requestValue;
    }
}
