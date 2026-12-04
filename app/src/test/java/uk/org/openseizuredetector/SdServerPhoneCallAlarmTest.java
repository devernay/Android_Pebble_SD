package uk.org.openseizuredetector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.List;

import uk.org.openseizuredetector.data.AlarmState;
import uk.org.openseizuredetector.data.SdData;
import uk.org.openseizuredetector.utils.OsdUtil;

/**
 * SMS and phone call alarm dispatch in SdServer.onSdDataReceived(), for every combination of
 * the SMSAlarm and PhoneCallAlarm settings: the phone call alarm (a broadcast to the
 * OpenSeizureDetector Dialler app) is sent exactly once per alarm episode when it is enabled,
 * whether or not SMS alarms are enabled, and never when it is disabled.
 * The service is constructed but not created (onCreate() starts the whole server); the few
 * fields onSdDataReceived() needs are set by reflection.  There is no seizure detector, so
 * the alarm state passed in is used as is.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SdServerPhoneCallAlarmTest {

    private static final String DIALLER_ALARM = "uk.org.openseizuredetector.dialler.ALARM";

    private Application mApp;
    private SdServer mSdServer;

    @Before
    public void setUp() throws Exception {
        mApp = RuntimeEnvironment.getApplication();
        mSdServer = Robolectric.buildService(SdServer.class).get();
        Handler handler = new Handler(Looper.getMainLooper());
        set("mHandler", handler);
        set("mUtil", new OsdUtil(mApp, handler));
        set("mNM", mApp.getSystemService(Context.NOTIFICATION_SERVICE));
        set("mSMSNumbers", new String[]{"0123456789"});
        mSdServer.mSdData = new SdData();
        mSdServer.mSmsTimerSecs = 30;
        mSdServer.mSdDataSourceName = "AndroidWear";
    }

    private void set(String name, Object value) throws Exception {
        Field f = SdServer.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(mSdServer, value);
    }

    private void configure(boolean smsAlarm, boolean phoneAlarm) throws Exception {
        set("mSMSAlarm", smsAlarm);
        set("mPhoneAlarm", phoneAlarm);
    }

    private void receive(int alarmState) {
        SdData sdData = new SdData();
        sdData.alarmState = alarmState;
        mSdServer.onSdDataReceived(sdData);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private long diallerBroadcasts() {
        List<Intent> intents = shadowOf(mApp).getBroadcastIntents();
        return intents.stream().filter(i -> DIALLER_ALARM.equals(i.getAction())).count();
    }

    /** Two analysis cycles of the same alarm episode. */
    private void alarmEpisode(int alarmState) {
        receive(alarmState);
        receive(alarmState);
    }

    @Test
    public void alarm_smsOn_phoneOn_sendsSmsAndOnePhoneCall() throws Exception {
        configure(true, true);
        alarmEpisode(AlarmState.ALARM);
        assertNotNull("SMS countdown not started", mSdServer.mSmsTimer);
        assertEquals(1, diallerBroadcasts());
    }

    @Test
    public void alarm_smsOn_phoneOff_sendsSmsAndNoPhoneCall() throws Exception {
        configure(true, false);
        alarmEpisode(AlarmState.ALARM);
        assertNotNull("SMS countdown not started", mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
    }

    @Test
    public void alarm_smsOff_phoneOn_sendsOnePhoneCallAndNoSms() throws Exception {
        configure(false, true);
        alarmEpisode(AlarmState.ALARM);
        assertNull("SMS countdown started with SMS alarms off", mSdServer.mSmsTimer);
        assertEquals(1, diallerBroadcasts());
    }

    @Test
    public void alarm_smsOff_phoneOff_sendsNothing() throws Exception {
        configure(false, false);
        alarmEpisode(AlarmState.ALARM);
        assertNull(mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
    }

    @Test
    public void fall_smsOff_phoneOn_sendsOnePhoneCall() throws Exception {
        configure(false, true);
        alarmEpisode(AlarmState.FALL);
        assertNull(mSdServer.mSmsTimer);
        assertEquals(1, diallerBroadcasts());
    }

    @Test
    public void alarm_whileMuted_sendsNothing() throws Exception {
        configure(true, true);
        mSdServer.cancelAudible();  // phone mute button
        alarmEpisode(AlarmState.ALARM);
        assertNull(mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
    }
}
