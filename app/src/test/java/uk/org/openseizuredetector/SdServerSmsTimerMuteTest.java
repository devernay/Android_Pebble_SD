package uk.org.openseizuredetector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.telephony.SmsManager;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowSmsManager;

import java.lang.reflect.Field;

import uk.org.openseizuredetector.utils.OsdUtil;

/**
 * The SMS countdown (SdServer.SmsTimer) must not send the SMS when it ends during a mute
 * (Cancel Audible), even if no analysis cycle has run since the mute started to stop it.
 * The service is constructed but not created (onCreate() starts the whole server); the few
 * fields SmsTimer.onFinish() needs are set by reflection.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SdServerSmsTimerMuteTest {

    private SdServer mSdServer;

    @Before
    public void setUp() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        mSdServer = Robolectric.buildService(SdServer.class).get();
        Handler handler = new Handler(Looper.getMainLooper());
        set("mHandler", handler);
        set("mUtil", new OsdUtil(app, handler));
        set("mSMSNumbers", new String[]{"0123456789"});
    }

    private void set(String name, Object value) throws Exception {
        Field f = SdServer.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(mSdServer, value);
    }

    private ShadowSmsManager.TextSmsParams lastSms() {
        SmsManager sm = mSdServer.getSystemService(SmsManager.class);
        return Shadow.<ShadowSmsManager>extract(sm).getLastSentTextMessageParams();
    }

    @Test
    public void countdownEnds_notMuted_sendsSms() {
        SdServer.SmsTimer timer = mSdServer.new SmsTimer(30_000, 1000);
        timer.onFinish();
        assertEquals(0L, timer.mTimeLeft);
        assertNotNull("SMS not sent", lastSms());
        assertEquals("0123456789", lastSms().getDestinationAddress());
    }

    @Test
    public void countdownEnds_whileMuted_sendsNoSms() throws Exception {
        SdServer.SmsTimer timer = mSdServer.new SmsTimer(30_000, 1000);
        mSdServer.cancelAudible();  // phone mute button (the watch's Mute does the same)
        timer.onFinish();
        assertEquals("countdown should count as finished", 0L, timer.mTimeLeft);
        assertNull("SMS sent while muted", lastSms());
    }
}
