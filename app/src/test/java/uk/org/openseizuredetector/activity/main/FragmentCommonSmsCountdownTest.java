package uk.org.openseizuredetector.activity.main;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import uk.org.openseizuredetector.SdServer;

/**
 * The main screen's Accept button cancels the SMS while the countdown is running
 * (FragmentCommon.isSmsCountdownRunning()), including before its first tick.
 * The service is constructed but not created; the timer is not started.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class FragmentCommonSmsCountdownTest {

    private SdServer mSdServer;

    @Before
    public void setUp() {
        mSdServer = Robolectric.buildService(SdServer.class).get();
    }

    @Test
    public void noTimer_notRunning() {
        mSdServer.mSmsTimer = null;
        assertFalse(FragmentCommon.isSmsCountdownRunning(mSdServer));
    }

    @Test
    public void beforeFirstTick_running() {
        mSdServer.mSmsTimer = mSdServer.new SmsTimer(30_000, 1000);  // mTimeLeft == -1
        assertTrue(FragmentCommon.isSmsCountdownRunning(mSdServer));
    }

    @Test
    public void afterTick_running() {
        mSdServer.mSmsTimer = mSdServer.new SmsTimer(30_000, 1000);
        mSdServer.mSmsTimer.mTimeLeft = 20_000;
        assertTrue(FragmentCommon.isSmsCountdownRunning(mSdServer));
    }

    @Test
    public void afterFinish_notRunning() {
        mSdServer.mSmsTimer = mSdServer.new SmsTimer(30_000, 1000);
        mSdServer.mSmsTimer.mTimeLeft = 0;
        assertFalse(FragmentCommon.isSmsCountdownRunning(mSdServer));
    }
}
