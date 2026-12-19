package ly.count.android.sdk;

interface RequestInfoProvider {
    boolean isHttpPostForced();

    boolean isDeviceAppCrawler();

    boolean ifShouldIgnoreCrawlers();

    int getRequestDropAgeHours();

    String getRequestSalt();

    /**
     * @return true while agents are ignored and the app shows that software or an AI agent drives it, so that no
     * immediate request other than the SDK behavior settings fetch goes out
     */
    default boolean ignoresAgentRequests() {
        return false;
    }
}
