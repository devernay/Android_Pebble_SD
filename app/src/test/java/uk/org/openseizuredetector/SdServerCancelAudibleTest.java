package uk.org.openseizuredetector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.os.CountDownTimer;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowCountDownTimer;

import java.lang.reflect.Field;

import org.robolectric.shadow.api.Shadow;

/**
 * Tests for SdServer's Cancel Audible (mute) timer, which is shared by the phone UI's
 * mute button (cancelAudible()) and the Wear OS watch app's Mute / Unmute actions
 * (startCancelAudible() / stopCancelAudible(), via SdDataSourceAw).
 * The service is constructed but not created (onCreate() starts the whole server).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SdServerCancelAudibleTest {

    private SdServer mSdServer;

    @Before
    public void setUp() {
        mSdServer = Robolectric.buildService(SdServer.class).get();
    }

    @Test
    public void notMutedInitially() {
        assertFalse(mSdServer.isAudibleCancelled());
        assertEquals(0L, mSdServer.getCancelAudibleEndMs());
    }

    @Test
    public void startCancelAudible_mutesForRequestedPeriod() {
        long before = System.currentTimeMillis();
        mSdServer.startCancelAudible(1800, "watch");
        long after = System.currentTimeMillis();

        assertTrue(mSdServer.isAudibleCancelled());
        assertEquals(1800L, mSdServer.cancelAudibleTimeRemaining());
        long endMs = mSdServer.getCancelAudibleEndMs();
        assertTrue("endMs=" + endMs, endMs >= before + 1_800_000L && endMs <= after + 1_800_000L);
    }

    @Test
    public void startCancelAudible_restartsRunningMute() {
        mSdServer.startCancelAudible(1800, "watch");
        long before = System.currentTimeMillis();
        mSdServer.startCancelAudible(600, "watch");
        long after = System.currentTimeMillis();

        assertTrue(mSdServer.isAudibleCancelled());
        long endMs = mSdServer.getCancelAudibleEndMs();
        assertTrue("endMs=" + endMs, endMs >= before + 600_000L && endMs <= after + 600_000L);
    }

    @Test
    public void stopCancelAudible_endsMute() {
        mSdServer.startCancelAudible(600, "watch");
        mSdServer.stopCancelAudible("watch");

        assertFalse(mSdServer.isAudibleCancelled());
        assertEquals(0L, mSdServer.getCancelAudibleEndMs());
    }

    @Test
    public void stopCancelAudible_whenNotMuted_isHarmless() {
        mSdServer.stopCancelAudible("watch");
        assertFalse(mSdServer.isAudibleCancelled());
        assertEquals(0L, mSdServer.getCancelAudibleEndMs());
    }

    @Test
    public void cancelAudible_phoneButtonStillTogglesWithDefaultPeriod() {
        long before = System.currentTimeMillis();
        mSdServer.cancelAudible();
        long after = System.currentTimeMillis();

        // Default CancelAudiblePeriod is 10 minutes.
        assertTrue(mSdServer.isAudibleCancelled());
        assertEquals(600L, mSdServer.cancelAudibleTimeRemaining());
        long endMs = mSdServer.getCancelAudibleEndMs();
        assertTrue("endMs=" + endMs, endMs >= before + 600_000L && endMs <= after + 600_000L);

        mSdServer.cancelAudible();
        assertFalse(mSdServer.isAudibleCancelled());
        assertEquals(0L, mSdServer.getCancelAudibleEndMs());
    }

    @Test
    public void cancelAudible_phoneButtonCancelsWatchMute() {
        mSdServer.startCancelAudible(1800, "watch");
        mSdServer.cancelAudible();
        assertFalse(mSdServer.isAudibleCancelled());
    }

    @Test
    public void muteExpires_afterPeriod() throws Exception {
        mSdServer.startCancelAudible(600, "watch");
        finishCancelAudibleTimer();

        assertFalse(mSdServer.isAudibleCancelled());
        assertEquals(0L, mSdServer.getCancelAudibleEndMs());
        // The stored end time is reset too, not just hidden by the flag.
        Field f = SdServer.class.getDeclaredField("mCancelAudibleEndMs");
        f.setAccessible(true);
        assertEquals(0L, f.getLong(mSdServer));
    }

    @Test
    public void cancelAudible_afterMuteExpired_startsNewMute() throws Exception {
        mSdServer.startCancelAudible(600, "watch");
        finishCancelAudibleTimer();

        // A single press of the phone's mute button after the previous mute ran out
        // should mute again, not just 'cancel' the expired timer.
        mSdServer.cancelAudible();
        assertTrue(mSdServer.isAudibleCancelled());
    }

    /**
     * Robolectric's ShadowCountDownTimer does not run the timer, so make the running
     * Cancel Audible timer finish, as it would at the end of the period.
     */
    private void finishCancelAudibleTimer() throws Exception {
        Field f = SdServer.class.getDeclaredField("mCancelAudibleTimer");
        f.setAccessible(true);
        CountDownTimer timer = (CountDownTimer) f.get(mSdServer);
        assertNotNull("cancel audible timer not running", timer);
        ShadowCountDownTimer shadowTimer = Shadow.<ShadowCountDownTimer>extract(timer);
        assertTrue(shadowTimer.hasStarted());
        shadowTimer.invokeFinish();
    }
}
