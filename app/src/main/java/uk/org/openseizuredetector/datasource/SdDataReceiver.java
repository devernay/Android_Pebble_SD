package uk.org.openseizuredetector.datasource;

import uk.org.openseizuredetector.data.SdData;

public interface SdDataReceiver {
    public void onSdDataReceived(SdData sdData);

    public void onSdDataFault(SdData sdData);

    /**
     * Issue #355: returns true when the receiver (normally SdServer) is being - or has
     * been - destroyed. Data sources check this in start() so that a delayed restart
     * callback which outlives the service shutdown cannot resurrect a "zombie" datasource
     * that keeps scanning/connecting with no service and no notification behind it.
     * Defaults to false so existing receivers (including test fakes) are unaffected.
     */
    default boolean isDestroying() {
        return false;
    }

    /*
     * User actions forwarded from a watch (used by SdDataSourceAw for the Wear OS
     * app's /osd/user_action messages).  These map onto the receiver's existing
     * 'Cancel Audible' (mute) and 'Accept Alarm' mechanisms.  The defaults do nothing
     * so existing receivers (including test fakes) are unaffected.
     */

    /** Source tag for mutes requested by the watch, used in the receiver's log. */
    String MUTE_SOURCE_WATCH = "watch";

    /**
     * Mute (cancel audible) alarms for periodSec seconds, restarting any mute already running.
     * In SdServer this is the full phone mute: alarms, fall alarms, SMS and phone call alerts
     * are all suppressed for the period, exactly as with the phone's own mute button.
     * @param source who asked for the mute (e.g. MUTE_SOURCE_WATCH), for the log.
     */
    default void startCancelAudible(long periodSec, String source) {
    }

    /** End the current mute (cancel audible) period, if any.  @param source as above. */
    default void stopCancelAudible(String source) {
    }

    /** Equivalent of the phone's 'Accept Alarm' action. */
    default void acceptAlarm() {
    }

    /** Wall clock time (epoch ms) at which the current mute ends, or 0 if not muted. */
    default long getCancelAudibleEndMs() {
        return 0;
    }
}
