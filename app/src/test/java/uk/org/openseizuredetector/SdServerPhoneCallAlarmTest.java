package uk.org.openseizuredetector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowCountDownTimer;
import org.robolectric.shadows.ShadowLooper;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import androidx.preference.PreferenceManager;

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
 * whether or not SMS alarms are enabled, and never when it is disabled.  Covered too: the HR
 * and O2 saturation alarms, mute from the watch (SdData.mMute) and from the phone (Cancel
 * Audible) - nothing is sent while muted, and an alarm still standing at unmute alerts - an
 * accept while the alarm stands, the #387 episode timeout (a new episode after a minute with
 * no alarm dispatched), and the Network data source forcing both alerts off.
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
        receive(alarmState, false, false, 0);
    }

    /**
     * One analysis cycle.  hrStanding / o2Standing raise a standing HR / O2 saturation alarm
     * (with the alarm enabled); mute is the watch's "Mute" value (SdData.mMute).
     */
    private void receive(int alarmState, boolean hrStanding, boolean o2Standing, int mute) {
        receive(alarmState, hrStanding, o2Standing, mute, false);
    }

    private void receive(int alarmState, boolean hrStanding, boolean o2Standing, int mute,
                         boolean hrFrozenFault) {
        SdData sdData = new SdData();
        sdData.alarmState = alarmState;
        sdData.mHRAlarmActive = hrStanding;
        sdData.mHRAlarmStanding = hrStanding;
        sdData.mO2SatAlarmActive = o2Standing;
        sdData.mO2SatAlarmStanding = o2Standing;
        sdData.mMute = mute;
        sdData.mHrFrozenFaultStanding = hrFrozenFault;
        mSdServer.onSdDataReceived(sdData);
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();
    }

    private void receiveHr(int cycles, int mute) {
        for (int i = 0; i < cycles; i++) receive(AlarmState.OK, true, false, mute);
    }

    private boolean getBoolean(String name) throws Exception {
        Field f = SdServer.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.getBoolean(mSdServer);
    }

    private long diallerBroadcasts() {
        List<Intent> intents = Shadow.<ShadowApplication>extract(mApp).getBroadcastIntents();
        return intents.stream().filter(i -> DIALLER_ALARM.equals(i.getAction())).count();
    }

    /**
     * Pretends that the last alarm dispatch (#387, mSmsEpisodeLastAlarmMillis) happened ms
     * earlier, instead of waiting for SMS_EPISODE_TIMEOUT_MS (1 min) to pass.
     */
    private void ageLastAlarm(long ms) throws Exception {
        Field f = SdServer.class.getDeclaredField("mSmsEpisodeLastAlarmMillis");
        f.setAccessible(true);
        f.setLong(mSdServer, f.getLong(mSdServer) - ms);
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

    // --- HR and O2 saturation alarms ---

    @Test
    public void hr_smsOff_phoneOn_sendsOnePhoneCall() throws Exception {
        configure(false, true);
        receiveHr(2, 0);
        assertNull("SMS countdown started with SMS alarms off", mSdServer.mSmsTimer);
        assertEquals(1, diallerBroadcasts());
    }

    @Test
    public void o2_smsOff_phoneOn_sendsOnePhoneCall() throws Exception {
        configure(false, true);
        receive(AlarmState.OK, false, true, 0);
        receive(AlarmState.OK, false, true, 0);
        assertNull("SMS countdown started with SMS alarms off", mSdServer.mSmsTimer);
        assertEquals(1, diallerBroadcasts());
    }

    @Test
    public void hr_smsOn_phoneOff_sendsSmsOnly() throws Exception {
        configure(true, false);
        receiveHr(2, 0);
        assertNotNull("SMS countdown not started", mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
    }

    // --- Mute (watch "Mute" value and phone Cancel Audible) ---

    @Test
    public void watchMute_hrStanding_smsOff_phoneOn_sendsNothing() throws Exception {
        configure(false, true);
        receiveHr(5, 1);
        assertNull(mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
    }

    @Test
    public void watchMute_hrStanding_smsOn_phoneOn_sendsNothing() throws Exception {
        configure(true, true);
        receiveHr(5, 1);
        assertNull("SMS countdown started while muted from the watch", mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
    }

    @Test
    public void watchMute_o2Standing_sendsNothing() throws Exception {
        configure(false, true);
        for (int i = 0; i < 5; i++) receive(AlarmState.OK, false, true, 1);
        assertNull(mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
    }

    /**
     * The fault override replaces the MUTE state with FAULT after muteCheck(), so the gate
     * must look at the mute sources, not only at the state.  A frozen HR fault (HR stuck at
     * one value) can stand together with an HR alarm when the stuck value is out of range.
     */
    @Test
    public void hr_watchMuteWithFrozenHrFault_sendsNothing() throws Exception {
        configure(false, true);
        for (int i = 0; i < 3; i++) receive(AlarmState.OK, true, false, 1, true);
        assertNull(mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
    }

    /**
     * The phone-mute twin of hr_watchMuteWithFrozenHrFault_sendsNothing: the fault override
     * replaces MUTE with FAULT, so only the mCancelAudible term of the dispatch gate keeps the
     * muted cycles from starting the episode (which would then send nothing at unmute).
     */
    @Test
    public void hr_phoneMuteWithFrozenHrFault_alertsAtUnmute() throws Exception {
        configure(false, true);
        mSdServer.cancelAudible();  // mute
        for (int i = 0; i < 2; i++) receive(AlarmState.OK, true, false, 0, true);
        assertEquals(0, diallerBroadcasts());
        mSdServer.cancelAudible();  // unmute, HR alarm and fault still standing
        receive(AlarmState.OK, true, false, 0, true);
        assertEquals(1, diallerBroadcasts());
    }

    /** Unlike alarm_whileMuted_sendsNothing, this reaches the HR dispatch block while muted. */
    @Test
    public void phoneMute_hrStanding_sendsNothing() throws Exception {
        configure(false, true);
        mSdServer.cancelAudible();  // phone mute button
        receiveHr(5, 0);
        assertNull(mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
    }

    @Test
    public void hrStartsDuringPhoneMute_smsOff_phoneOn_alertsAtUnmute() throws Exception {
        configure(false, true);
        mSdServer.cancelAudible();  // mute
        receiveHr(2, 0);
        assertEquals(0, diallerBroadcasts());
        mSdServer.cancelAudible();  // unmute, HR alarm still standing
        receiveHr(2, 0);
        assertNull(mSdServer.mSmsTimer);
        assertEquals(1, diallerBroadcasts());
    }

    @Test
    public void hrStartsDuringPhoneMute_smsOn_phoneOn_alertsAtUnmute() throws Exception {
        configure(true, true);
        mSdServer.cancelAudible();  // mute
        receiveHr(2, 0);
        assertNull(mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
        mSdServer.cancelAudible();  // unmute, HR alarm still standing
        receiveHr(2, 0);
        assertNotNull("SMS countdown not started at unmute", mSdServer.mSmsTimer);
        assertEquals(1, diallerBroadcasts());
    }

    @Test
    public void hrStartsDuringWatchMute_alertsAtUnmute() throws Exception {
        configure(false, true);
        receiveHr(3, 1);
        assertEquals(0, diallerBroadcasts());
        receiveHr(2, 0);
        assertEquals(1, diallerBroadcasts());
    }

    @Test
    public void muteThenUnmute_duringAlarm_alertsAgain() throws Exception {
        configure(false, true);
        receive(AlarmState.ALARM);
        assertEquals(1, diallerBroadcasts());
        receive(AlarmState.ALARM, false, false, 1);  // watch mute: ends the episode
        assertEquals(1, diallerBroadcasts());
        receive(AlarmState.ALARM);
        assertEquals(2, diallerBroadcasts());
    }

    // --- Accept ---

    /**
     * Pins the current rule (#249, maintainer decision pending): an accept ends the episode,
     * so with SMS off an alarm that still stands calls again on the next cycle.
     */
    @Test
    public void accept_whileAlarmStands_phoneOnly_startsNewEpisode() throws Exception {
        configure(false, true);
        receive(AlarmState.ALARM);
        mSdServer.acceptAlarm();
        receive(AlarmState.ALARM);
        assertEquals(2, diallerBroadcasts());
    }

    // --- #387 episode timeout (SMS_EPISODE_TIMEOUT_MS = 1 min with no alarm dispatched) ---

    @Test
    public void timeout_phoneOnly_alarmAfterOneMinuteWithoutAlarm_callsAgain() throws Exception {
        configure(false, true);
        receive(AlarmState.ALARM);
        receive(AlarmState.OK);
        assertEquals(1, diallerBroadcasts());
        ageLastAlarm(61_000);
        receive(AlarmState.ALARM);  // a later, separate seizure
        assertNull(mSdServer.mSmsTimer);
        assertEquals(2, diallerBroadcasts());
    }

    @Test
    public void timeout_phoneOnly_alarmWithinOneMinute_doesNotCallAgain() throws Exception {
        configure(false, true);
        receive(AlarmState.ALARM);
        receive(AlarmState.OK);     // a brief dip back to OK (#249)
        ageLastAlarm(59_000);
        receive(AlarmState.ALARM);
        assertEquals(1, diallerBroadcasts());
    }

    /** Each cycle of a standing alarm refreshes the timeout, so a long alarm stays one episode. */
    @Test
    public void timeout_alarmStandingForMinutes_doesNotCallAgain() throws Exception {
        configure(false, true);
        receive(AlarmState.ALARM);
        for (int i = 0; i < 4; i++) {
            ageLastAlarm(50_000);
            receive(AlarmState.ALARM);
        }
        assertEquals(1, diallerBroadcasts());
    }

    /** As above, for an HR alarm standing while the state is OK. */
    @Test
    public void timeout_hrStandingForMinutes_doesNotCallAgain() throws Exception {
        configure(false, true);
        receiveHr(1, 0);
        for (int i = 0; i < 4; i++) {
            ageLastAlarm(50_000);
            receiveHr(1, 0);
        }
        assertEquals(1, diallerBroadcasts());
    }

    @Test
    public void timeout_smsOn_alarmAfterOneMinuteWithoutAlarm_startsFreshSmsCountdown() throws Exception {
        configure(true, false);
        receive(AlarmState.ALARM);
        SdServer.SmsTimer first = mSdServer.mSmsTimer;
        assertNotNull("SMS countdown not started", first);
        Shadow.<ShadowCountDownTimer>extract(first).invokeFinish();  // first SMS sent
        receive(AlarmState.OK);
        receive(AlarmState.ALARM);  // within the minute: same episode
        assertNotNull(mSdServer.mSmsTimer);
        assertSame("SMS countdown restarted within the timeout", first, mSdServer.mSmsTimer);
        receive(AlarmState.OK);
        ageLastAlarm(61_000);
        receive(AlarmState.ALARM);  // a later, separate seizure
        assertNotNull(mSdServer.mSmsTimer);
        assertNotSame("no fresh SMS countdown after the timeout", first, mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
    }

    /**
     * The mute gate comes first: an alarm during a mute sends nothing even when the timeout
     * has passed, and the alarm still standing at unmute alerts once.
     */
    @Test
    public void timeout_passedWhileMuted_sendsNothingUntilUnmute() throws Exception {
        configure(false, true);
        receive(AlarmState.ALARM);
        assertEquals(1, diallerBroadcasts());
        mSdServer.cancelAudible();  // phone mute button
        ageLastAlarm(61_000);
        receive(AlarmState.ALARM);
        receive(AlarmState.ALARM);
        assertEquals("called while muted", 1, diallerBroadcasts());
        mSdServer.cancelAudible();  // unmute, alarm still standing
        receive(AlarmState.ALARM);
        receive(AlarmState.ALARM);
        assertEquals(2, diallerBroadcasts());
    }

    // --- Network data source (updatePrefs()) ---

    private void setPrefs(String dataSource) {
        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(mApp);
        sp.edit()
                .putString("DataSource", dataSource)
                .putBoolean("SMSAlarm", true)
                .putBoolean("PhoneCallAlarm", true)
                .commit();
    }

    @Test
    public void networkDataSource_updatePrefs_forcesSmsAndPhoneCallOff() throws Exception {
        setPrefs("Network");
        mSdServer.updatePrefs();
        assertEquals("Network", mSdServer.mSdDataSourceName);
        assertFalse("mSMSAlarm not forced off", getBoolean("mSMSAlarm"));
        assertFalse("mPhoneAlarm not forced off", getBoolean("mPhoneAlarm"));
        alarmEpisode(AlarmState.ALARM);
        assertNull(mSdServer.mSmsTimer);
        assertEquals(0, diallerBroadcasts());
    }

    @Test
    public void androidWearDataSource_updatePrefs_keepsPhoneCallOn() throws Exception {
        setPrefs("AndroidWear");
        mSdServer.updatePrefs();
        assertEquals("AndroidWear", mSdServer.mSdDataSourceName);
        assertTrue("mPhoneAlarm forced off for AndroidWear", getBoolean("mPhoneAlarm"));
    }
}
