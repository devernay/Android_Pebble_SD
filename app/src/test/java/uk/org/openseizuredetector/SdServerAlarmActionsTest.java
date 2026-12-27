package uk.org.openseizuredetector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowCountDownTimer;
import org.robolectric.shadows.ShadowNotificationManager;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowLooper;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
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
 * SdServer behaviour for the actions a Wear OS watch can now trigger (accept / mute), driven
 * through onSdDataReceived() as the data sources do:
 * - an accept (watch Dismiss) never cancels or restarts a pending SMS countdown;
 * - a mute turns ALARM into MUTE, stops the SMS countdown, and the persistent notification
 *   says "Muted until HH:MM" instead of "OK".
 * The service is constructed but not created (onCreate() starts the whole server); the few
 * fields onSdDataReceived() needs are set by reflection.  There is no seizure detector, so
 * the alarm state passed in is used as is.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SdServerAlarmActionsTest {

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
        set("mSMSAlarm", true);
        set("mPhoneAlarm", true);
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

    /** One analysis result with the given state, then run what it posted to the main thread. */
    private void receive(int alarmState) {
        receive(alarmState, false);
    }

    /** As receive(int), with an HR alarm standing (and enabled) if hrStanding. */
    private void receive(int alarmState, boolean hrStanding) {
        SdData sdData = new SdData();
        sdData.alarmState = alarmState;
        sdData.mHRAlarmActive = hrStanding;
        sdData.mHRAlarmStanding = hrStanding;
        mSdServer.onSdDataReceived(sdData);
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();
    }

    /** As receive(int), with an O2 saturation alarm standing (and enabled) if o2Standing. */
    private void receiveO2(int alarmState, boolean o2Standing) {
        SdData sdData = new SdData();
        sdData.alarmState = alarmState;
        sdData.mO2SatAlarmActive = o2Standing;
        sdData.mO2SatAlarmStanding = o2Standing;
        mSdServer.onSdDataReceived(sdData);
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();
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

    private long diallerBroadcasts() {
        List<Intent> intents = Shadow.<ShadowApplication>extract(mApp).getBroadcastIntents();
        return intents.stream().filter(i -> DIALLER_ALARM.equals(i.getAction())).count();
    }

    private String notificationTitle() {
        NotificationManager nm = (NotificationManager) mApp.getSystemService(Context.NOTIFICATION_SERVICE);
        List<Notification> all = Shadow.<ShadowNotificationManager>extract(nm).getAllNotifications();
        assertFalse("no notification posted", all.isEmpty());
        return String.valueOf(all.get(all.size() - 1).extras.getCharSequence(Notification.EXTRA_TITLE));
    }

    // ------------------------------------------------------------- accept vs SMS countdown

    @Test
    public void accept_beforeFirstTick_doesNotRestartSmsCountdown() {
        receive(AlarmState.ALARM);
        SdServer.SmsTimer timer = mSdServer.mSmsTimer;
        assertNotNull("ALARM should start the SMS countdown", timer);
        assertEquals("no tick yet", -1L, timer.mTimeLeft);
        long dialled = diallerBroadcasts();

        mSdServer.acceptAlarm();   // e.g. watch Dismiss
        receive(AlarmState.ALARM); // the seizure is still detected

        assertSame("SMS countdown was restarted", timer, mSdServer.mSmsTimer);
        assertTrue(Shadow.<ShadowCountDownTimer>extract(timer).hasStarted());
        assertEquals("phone call alarm re-sent", dialled, diallerBroadcasts());
    }

    @Test
    public void accept_duringSmsCountdown_doesNotRestartIt() {
        receive(AlarmState.ALARM);
        SdServer.SmsTimer timer = mSdServer.mSmsTimer;
        assertNotNull(timer);
        Shadow.<ShadowCountDownTimer>extract(timer).invokeTick(20_000);
        long dialled = diallerBroadcasts();

        for (int i = 0; i < 3; i++) {  // repeated Dismiss taps while the alarm stands
            mSdServer.acceptAlarm();
            receive(AlarmState.ALARM);
        }

        assertSame("SMS countdown was restarted", timer, mSdServer.mSmsTimer);
        assertEquals(20_000L, timer.mTimeLeft);
        assertEquals("phone call alarm re-sent", dialled, diallerBroadcasts());
    }

    @Test
    public void accept_whileSmsTimerStartIsQueued_doesNotRestartIt() {
        SdData sdData = new SdData();
        sdData.alarmState = AlarmState.ALARM;
        mSdServer.onSdDataReceived(sdData);  // posts the timer creation, not run yet
        assertNull(mSdServer.mSmsTimer);
        assertTrue(mSdServer.isSmsCountdownPending());

        mSdServer.acceptAlarm();
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();
        SdServer.SmsTimer timer = mSdServer.mSmsTimer;
        assertNotNull(timer);
        receive(AlarmState.ALARM);

        assertSame("SMS countdown was restarted", timer, mSdServer.mSmsTimer);
    }

    @Test
    public void accept_afterSmsSent_nextAlarmStartsNewEpisode() {
        receive(AlarmState.ALARM);
        SdServer.SmsTimer timer = mSdServer.mSmsTimer;
        assertNotNull(timer);
        Shadow.<ShadowCountDownTimer>extract(timer).invokeFinish();  // SMS sent
        assertEquals(0L, timer.mTimeLeft);
        assertFalse(mSdServer.isSmsCountdownPending());
        long dialled = diallerBroadcasts();

        mSdServer.acceptAlarm();
        receive(AlarmState.ALARM);

        // Unchanged behaviour: once the SMS has gone, accept ends the episode and a new
        // alarm sends a fresh one.
        assertNotNull(mSdServer.mSmsTimer);
        assertNotSame(timer, mSdServer.mSmsTimer);
        assertTrue(diallerBroadcasts() > dialled);
    }

    @Test
    public void accept_duringSmsCountdown_episodeStaysOpenWhileAlarmStands() {
        receive(AlarmState.ALARM);
        SdServer.SmsTimer timer = mSdServer.mSmsTimer;
        mSdServer.acceptAlarm();
        Shadow.<ShadowCountDownTimer>extract(timer).invokeFinish();  // SMS sent, alarm still standing
        long dialled = diallerBroadcasts();

        receive(AlarmState.ALARM);

        // No second SMS countdown or phone call for the same, continuous alarm.
        assertSame(timer, mSdServer.mSmsTimer);
        assertEquals(dialled, diallerBroadcasts());
    }

    @Test
    public void accept_duringSmsCountdown_laterAlarmAfterOk_sendsFreshSms() {
        receive(AlarmState.ALARM);
        SdServer.SmsTimer timer = mSdServer.mSmsTimer;
        mSdServer.acceptAlarm();             // watch Dismiss during the countdown
        receive(AlarmState.OK);              // countdown still pending: episode stays open
        receive(AlarmState.ALARM);
        assertSame("SMS countdown was restarted", timer, mSdServer.mSmsTimer);
        Shadow.<ShadowCountDownTimer>extract(timer).invokeFinish();      // SMS sent
        receive(AlarmState.OK);              // alarm clears: the deferred accept ends the episode

        receive(AlarmState.ALARM);           // a later seizure

        assertNotNull(mSdServer.mSmsTimer);
        assertNotSame("later alarm did not start a fresh SMS countdown", timer, mSdServer.mSmsTimer);
    }

    /**
     * An HR alarm can stand while the state is OK.  A deferred accept must not end the episode
     * then: the HR block would re-send the SMS and phone call alarm in the same cycle.
     */
    @Test
    public void accept_duringSmsCountdown_hrStandingWithStateOk_episodeStaysOpen() {
        receive(AlarmState.OK, true);
        SdServer.SmsTimer timer = mSdServer.mSmsTimer;
        assertNotNull("HR alarm should start the SMS countdown", timer);
        mSdServer.acceptAlarm();             // watch Dismiss during the countdown
        Shadow.<ShadowCountDownTimer>extract(timer).invokeFinish();      // SMS sent, HR alarm still standing
        long dialled = diallerBroadcasts();

        receive(AlarmState.OK, true);
        receive(AlarmState.OK, true);

        assertSame("SMS countdown was restarted", timer, mSdServer.mSmsTimer);
        assertEquals("phone call alarm re-sent", dialled, diallerBroadcasts());

        receive(AlarmState.OK, false);       // HR alarm clears: the deferred accept ends the episode
        receive(AlarmState.OK, true);        // a later HR alarm
        assertNotSame("later HR alarm did not start a fresh SMS countdown", timer, mSdServer.mSmsTimer);
        assertTrue(diallerBroadcasts() > dialled);
    }

    /** The O2 saturation twin of the HR test above. */
    @Test
    public void accept_duringSmsCountdown_o2StandingWithStateOk_episodeStaysOpen() {
        receiveO2(AlarmState.OK, true);
        SdServer.SmsTimer timer = mSdServer.mSmsTimer;
        assertNotNull("O2 alarm should start the SMS countdown", timer);
        mSdServer.acceptAlarm();             // watch Dismiss during the countdown
        Shadow.<ShadowCountDownTimer>extract(timer).invokeFinish();      // SMS sent, O2 alarm still standing
        long dialled = diallerBroadcasts();

        receiveO2(AlarmState.OK, true);
        receiveO2(AlarmState.OK, true);

        assertSame("SMS countdown was restarted", timer, mSdServer.mSmsTimer);
        assertEquals("phone call alarm re-sent", dialled, diallerBroadcasts());

        receiveO2(AlarmState.OK, false);     // O2 alarm clears: the deferred accept ends the episode
        receiveO2(AlarmState.OK, true);      // a later O2 alarm
        assertNotSame("later O2 alarm did not start a fresh SMS countdown", timer, mSdServer.mSmsTimer);
        assertTrue(diallerBroadcasts() > dialled);
    }

    @Test
    public void stopSmsTimer_beforeQueuedStartRuns_cancelsIt() {
        SdData sdData = new SdData();
        sdData.alarmState = AlarmState.ALARM;
        mSdServer.onSdDataReceived(sdData);
        mSdServer.stopSmsTimer();
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();

        assertNull(mSdServer.mSmsTimer);
        assertFalse(mSdServer.isSmsCountdownPending());
    }

    // ------------------------------------------------------------- #387 episode timeout

    /**
     * After an accept during the countdown the episode stays open while the alarm stands, and
     * each cycle of the standing alarm refreshes the #387 timeout: no second SMS or call.
     */
    @Test
    public void accept_duringSmsCountdown_alarmStandsForMinutes_noSecondSms() throws Exception {
        receive(AlarmState.ALARM);
        SdServer.SmsTimer timer = mSdServer.mSmsTimer;
        mSdServer.acceptAlarm();             // watch Dismiss during the countdown
        Shadow.<ShadowCountDownTimer>extract(timer).invokeFinish();      // SMS sent
        long dialled = diallerBroadcasts();

        for (int i = 0; i < 4; i++) {        // the alarm stands for more than 3 minutes
            ageLastAlarm(50_000);
            receive(AlarmState.ALARM);
        }

        assertSame("SMS countdown was restarted", timer, mSdServer.mSmsTimer);
        assertEquals("phone call alarm re-sent", dialled, diallerBroadcasts());
    }

    /**
     * An accept during the countdown, then no alarm cycle for over a minute (e.g. the data
     * source sent nothing, or only faults): the timeout ends that episode at the next alarm,
     * which starts a new one.  The old deferred accept must not end the new episode at its
     * first OK.
     */
    @Test
    public void accept_duringSmsCountdown_thenTimeout_newEpisodeIsNotEndedByOldAccept() throws Exception {
        receive(AlarmState.ALARM);
        SdServer.SmsTimer first = mSdServer.mSmsTimer;
        mSdServer.acceptAlarm();             // deferred: the countdown is pending
        Shadow.<ShadowCountDownTimer>extract(first).invokeFinish();      // first SMS sent
        long dialled = diallerBroadcasts();
        ageLastAlarm(61_000);

        receive(AlarmState.ALARM);           // a new episode, after the timeout
        SdServer.SmsTimer second = mSdServer.mSmsTimer;
        assertNotSame("no fresh SMS countdown after the timeout", first, second);
        assertTrue("no phone call alarm for the new episode", diallerBroadcasts() > dialled);
        long dialledNew = diallerBroadcasts();
        Shadow.<ShadowCountDownTimer>extract(second).invokeFinish();     // second SMS sent

        receive(AlarmState.OK);              // nobody accepted this episode: it stays open
        receive(AlarmState.ALARM);           // within the minute: same episode

        assertSame("the old accept ended the new episode", second, mSdServer.mSmsTimer);
        assertEquals(dialledNew, diallerBroadcasts());
    }

    /**
     * SMSDelayPeriod longer than the #387 timeout: after more than a minute with no alarm, a
     * new alarm starts a new episode while the first countdown is still running.  That
     * countdown must not be restarted (it would push the SMS back by the full delay); the new
     * episode's phone call alarm is sent.
     */
    @Test
    public void longSmsDelay_timeoutDuringCountdown_doesNotRestartIt() throws Exception {
        mSdServer.mSmsTimerSecs = 120;
        receive(AlarmState.ALARM);
        SdServer.SmsTimer timer = mSdServer.mSmsTimer;
        assertNotNull(timer);
        Shadow.<ShadowCountDownTimer>extract(timer).invokeTick(50_000);
        receive(AlarmState.OK);
        long dialled = diallerBroadcasts();
        ageLastAlarm(61_000);

        receive(AlarmState.ALARM);           // new episode, first countdown still pending

        assertSame("SMS countdown was restarted", timer, mSdServer.mSmsTimer);
        assertEquals(50_000L, timer.mTimeLeft);
        assertTrue("no phone call alarm for the new episode", diallerBroadcasts() > dialled);
    }

    // ------------------------------------------------------------- mute

    @Test
    public void mute_turnsAlarmIntoMute_stopsSmsCountdown_andNotificationSaysMuted() {
        receive(AlarmState.ALARM);
        assertNotNull(mSdServer.mSmsTimer);
        long dialled = diallerBroadcasts();

        mSdServer.startCancelAudible(600, "watch");
        receive(AlarmState.ALARM);

        assertEquals(AlarmState.MUTE, mSdServer.mSdData.alarmState);
        assertNull("SMS countdown not stopped", mSdServer.mSmsTimer);
        assertEquals(dialled, diallerBroadcasts());
        String title = notificationTitle();
        assertTrue("title=" + title, title.startsWith("Muted until "));
        assertFalse("title=" + title, title.equals("OK"));
    }

    /** The title changes when the mute starts and ends, not at the next analysis cycle. */
    @Test
    public void notification_followsMuteStartAndEnd_withoutWaitingForData() {
        receive(AlarmState.OK);
        assertEquals("OK", notificationTitle());

        mSdServer.startCancelAudible(600, "watch");
        assertTrue(notificationTitle().startsWith("Muted until "));

        mSdServer.stopCancelAudible("watch");
        assertEquals("OK", notificationTitle());
    }

    @Test
    public void notification_saysOkAgain_whenMutePeriodEnds() throws Exception {
        receive(AlarmState.OK);
        mSdServer.startCancelAudible(600, "watch");
        assertTrue(notificationTitle().startsWith("Muted until "));

        Field f = SdServer.class.getDeclaredField("mCancelAudibleTimer");
        f.setAccessible(true);
        Shadow.<ShadowCountDownTimer>extract(f.get(mSdServer)).invokeFinish();

        assertEquals("OK", notificationTitle());
    }

    /** A standing ALARM notification is not replaced by the mute: that is left to the next cycle. */
    @Test
    public void mute_duringAlarmNotification_leavesItToTheNextCycle() {
        receive(AlarmState.ALARM);
        String alarmTitle = notificationTitle();

        mSdServer.startCancelAudible(600, "watch");

        assertEquals(alarmTitle, notificationTitle());
    }

    @Test
    public void notification_saysOkAgain_afterMuteEnds() {
        mSdServer.startCancelAudible(600, "watch");
        receive(AlarmState.OK);
        assertTrue(notificationTitle().startsWith("Muted until "));

        mSdServer.stopCancelAudible("watch");
        receive(AlarmState.OK);
        assertEquals("OK", notificationTitle());
    }
}
