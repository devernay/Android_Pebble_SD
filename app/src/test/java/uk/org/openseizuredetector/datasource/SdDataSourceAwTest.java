package uk.org.openseizuredetector.datasource;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.preference.PreferenceManager;

import com.google.android.gms.wearable.MessageEvent;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import uk.org.openseizuredetector.data.SdData;

/**
 * Tests for the Wear OS watch app protocol handled by SdDataSourceAw:
 * /osd/user_action (watch -> phone) and /osd/alarm_state (phone -> watch).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SdDataSourceAwTest {

    /** Records the user action calls that SdDataSourceAw forwards to its receiver (SdServer). */
    static class RecordingReceiver implements SdDataReceiver {
        final List<String> calls = new ArrayList<>();
        long cancelAudibleEndMs = 0;
        boolean destroying = false;

        @Override
        public boolean isDestroying() {
            return destroying;
        }

        @Override
        public void onSdDataReceived(SdData sdData) {
        }

        @Override
        public void onSdDataFault(SdData sdData) {
        }

        @Override
        public void startCancelAudible(long periodSec, String source) {
            assertEquals(SdDataReceiver.MUTE_SOURCE_WATCH, source);
            calls.add("startCancelAudible:" + periodSec);
        }

        @Override
        public void stopCancelAudible(String source) {
            assertEquals(SdDataReceiver.MUTE_SOURCE_WATCH, source);
            calls.add("stopCancelAudible");
        }

        @Override
        public void acceptAlarm() {
            calls.add("acceptAlarm");
        }

        @Override
        public long getCancelAudibleEndMs() {
            return cancelAudibleEndMs;
        }
    }

    private Context mContext;
    private RecordingReceiver mReceiver;
    private SdDataSourceAw mDataSource;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        PreferenceManager.getDefaultSharedPreferences(mContext).edit().clear().commit();
        mReceiver = new RecordingReceiver();
        mDataSource = new SdDataSourceAw(mContext, new Handler(Looper.getMainLooper()), mReceiver);
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static MessageEvent messageEvent(String path, String data) {
        MessageEvent event = mock(MessageEvent.class);
        when(event.getPath()).thenReturn(path);
        when(event.getData()).thenReturn(bytes(data));
        return event;
    }

    // ---------------------------------------------------------------- /osd/user_action

    private void setCancelAudiblePeriod(String minutes) {
        PreferenceManager.getDefaultSharedPreferences(mContext).edit()
                .putString("CancelAudiblePeriod", minutes).commit();
    }

    @Test
    public void mute_startsCancelAudibleForRequestedPeriod() {
        setCancelAudiblePeriod("30");
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":600}"));
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":1800}"));
        assertEquals(List.of("startCancelAudible:600", "startCancelAudible:1800"), mReceiver.calls);
    }

    // D4: length = min(requested, CancelAudiblePeriod * 60, 3600 s)

    @Test
    public void mute_belowPhonePeriod_usesRequestedPeriod() {
        setCancelAudiblePeriod("10");
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":599}"));
        assertEquals(List.of("startCancelAudible:599"), mReceiver.calls);
    }

    @Test
    public void mute_abovePhonePeriod_isClampedToPhonePeriod() {
        setCancelAudiblePeriod("10");
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":601}"));
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":1800}"));
        assertEquals(List.of("startCancelAudible:600", "startCancelAudible:600"), mReceiver.calls);
    }

    @Test
    public void mute_releasedWatchHour_withDefaultPeriod_isClampedToTenMinutes() {
        // The released watch V0.0.1 sends 3600 s from its "Pause 1h" action.
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":3600}"));
        assertEquals(List.of("startCancelAudible:600"), mReceiver.calls);
    }

    @Test
    public void mute_aboveHour_withPhonePeriodOverAnHour_isClampedToOneHour() {
        setCancelAudiblePeriod("120");
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":3601}"));
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":7200}"));
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":1e30}"));
        assertEquals(List.of("startCancelAudible:3600", "startCancelAudible:3600",
                "startCancelAudible:3600"), mReceiver.calls);
        assertEquals(3600L, SdDataSourceAw.MAX_MUTE_PERIOD_SEC);
    }

    @Test
    public void mute_unparsableOrInvalidPhonePeriod_usesDefaultTenMinutes() {
        for (String period : new String[]{"abc", "", "10.5", " 10", "0", "-5", "99999999999"}) {
            setCancelAudiblePeriod(period);
            mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":1800}"));
        }
        PreferenceManager.getDefaultSharedPreferences(mContext).edit()
                .putInt("CancelAudiblePeriod", 30).commit();  // wrong type
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":1800}"));
        assertEquals(8, mReceiver.calls.size());
        for (String call : mReceiver.calls) {
            assertEquals("startCancelAudible:600", call);
        }
    }

    @Test
    public void watchMutePeriodSec_boundaries() {
        assertEquals(600L, SdDataSourceAw.watchMutePeriodSec(600, "10"));
        assertEquals(600L, SdDataSourceAw.watchMutePeriodSec(601, "10"));
        assertEquals(1L, SdDataSourceAw.watchMutePeriodSec(1, "10"));
        assertEquals(3600L, SdDataSourceAw.watchMutePeriodSec(3600, "60"));
        assertEquals(3600L, SdDataSourceAw.watchMutePeriodSec(3601, "61"));
        assertEquals(3600L, SdDataSourceAw.watchMutePeriodSec(Long.MAX_VALUE, "2147483647"));
        assertEquals(600L, SdDataSourceAw.watchMutePeriodSec(3600, null));
    }

    @Test
    public void mute_secondsAsNumericString_isAccepted() {
        // org.json's optLong() converts numeric strings; accepted deliberately.
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":\"600\"}"));
        assertEquals(List.of("startCancelAudible:600"), mReceiver.calls);
    }

    @Test
    public void userAction_whileReceiverIsDestroying_isIgnored() {
        mReceiver.destroying = true;
        mDataSource.handleUserAction(bytes("{\"action\":\"mute\",\"seconds\":600}"));
        mDataSource.handleUserAction(bytes("{\"action\":\"unmute\"}"));
        mDataSource.handleUserAction(bytes("{\"action\":\"accept\"}"));
        assertTrue("unexpected calls: " + mReceiver.calls, mReceiver.calls.isEmpty());
    }

    @Test
    public void unmute_stopsCancelAudible() {
        mDataSource.handleUserAction(bytes("{\"action\":\"unmute\"}"));
        assertEquals(List.of("stopCancelAudible"), mReceiver.calls);
    }

    @Test
    public void accept_acceptsAlarm() {
        mDataSource.handleUserAction(bytes("{\"action\":\"accept\"}"));
        assertEquals(List.of("acceptAlarm"), mReceiver.calls);
    }

    @Test
    public void mute_withMissingOrInvalidSeconds_isIgnored() {
        String[] messages = {
                "{\"action\":\"mute\"}",
                "{\"action\":\"mute\",\"seconds\":-600}",
                "{\"action\":\"mute\",\"seconds\":0}",
                "{\"action\":\"mute\",\"seconds\":\"abc\"}",
                "{\"action\":\"mute\",\"seconds\":true}",
                "{\"action\":\"mute\",\"seconds\":null}",
                "{\"action\":\"mute\",\"seconds\":\"\"}",
                "{\"action\":\"mute\",\"seconds\":-1e30}",
        };
        for (String msg : messages) {
            mDataSource.handleUserAction(bytes(msg));
        }
        assertTrue("unexpected calls: " + mReceiver.calls, mReceiver.calls.isEmpty());
    }

    @Test
    public void mute_atMaximumPeriod_isAccepted() {
        setCancelAudiblePeriod("60");
        mDataSource.handleUserAction(bytes(
                "{\"action\":\"mute\",\"seconds\":" + SdDataSourceAw.MAX_MUTE_PERIOD_SEC + "}"));
        assertEquals(List.of("startCancelAudible:" + SdDataSourceAw.MAX_MUTE_PERIOD_SEC),
                mReceiver.calls);
    }

    @Test
    public void unknownOrMissingAction_isIgnored() {
        String[] messages = {
                "{\"action\":\"snooze\",\"seconds\":600}",
                "{\"action\":\"MUTE\",\"seconds\":600}",
                "{\"action\":\"\"}",
                "{\"seconds\":600}",
                "{}",
        };
        for (String msg : messages) {
            mDataSource.handleUserAction(bytes(msg));
        }
        assertTrue("unexpected calls: " + mReceiver.calls, mReceiver.calls.isEmpty());
    }

    @Test
    public void malformedJson_isIgnored() {
        String[] messages = {
                "",
                "mute",
                "{\"action\":\"mute\",\"seconds\":600",
                "[\"mute\",600]",
                "null",
        };
        for (String msg : messages) {
            mDataSource.handleUserAction(bytes(msg));
        }
        mDataSource.handleUserAction(new byte[]{(byte) 0xff, (byte) 0xfe, 0x00});
        assertTrue("unexpected calls: " + mReceiver.calls, mReceiver.calls.isEmpty());
    }

    @Test
    public void onMessageReceived_dispatchesUserActionPath() {
        setCancelAudiblePeriod("10");
        mDataSource.onMessageReceived(messageEvent("/osd/user_action",
                "{\"action\":\"mute\",\"seconds\":600}"));
        mDataSource.onMessageReceived(messageEvent("/osd/user_action", "{\"action\":\"accept\"}"));
        mDataSource.onMessageReceived(messageEvent("/osd/user_action", "{\"action\":\"unmute\"}"));
        assertEquals(List.of("startCancelAudible:600", "acceptAlarm", "stopCancelAudible"),
                mReceiver.calls);
    }

    @Test
    public void onMessageReceived_userActionOnOtherPath_isNotDispatched() {
        mDataSource.onMessageReceived(messageEvent("/osd/hr_data", "{\"action\":\"accept\"}"));
        mDataSource.onMessageReceived(messageEvent("/osd/unknown", "{\"action\":\"accept\"}"));
        assertTrue("unexpected calls: " + mReceiver.calls, mReceiver.calls.isEmpty());
    }

    // ---------------------------------------------------------------- /osd/alarm_state

    @Test
    public void alarmState_containsStateMuteAndDefaultFlags() throws Exception {
        mDataSource.mSdData.alarmState = 2;
        mDataSource.mSdData.alarmPhrase = "ALARM";
        mReceiver.cancelAudibleEndMs = 1_700_000_600_000L;

        JSONObject json = mDataSource.buildAlarmStateJson(1_700_000_000_000L, false);

        assertEquals(2, json.getInt("alarm_state"));
        assertEquals("ALARM", json.getString("alarm_phrase"));
        assertEquals(1_700_000_600_000L, json.getLong("muted_until_ms"));
        // AudibleAlarm defaults to true (SdServer.updatePrefs()): sound + vibration on the watch
        assertTrue(json.getBoolean("audible_alarm_enabled"));
        assertTrue(json.getBoolean("audible_warning_enabled"));
        assertFalse(json.getBoolean("vibrate_only_alerts"));
        assertEquals(1_700_000_000_000L, json.getLong("phone_sent_ms"));
        // Not an accel response, so no latency echo
        assertFalse(json.has("accel_seq"));
        assertFalse(json.has("accel_sent_ms"));
        assertFalse(json.has("phone_received_ms"));
    }

    @Test
    public void alarmState_notMuted_sendsZero() throws Exception {
        JSONObject json = mDataSource.buildAlarmStateJson(1000L, false);
        assertEquals(0L, json.getLong("muted_until_ms"));
    }

    /** D3: the phone's audible settings map to watch vibrate-only, never to a silent watch. */
    @Test
    public void alarmState_audiblePreferences_mapToVibrateOnly_neverSilent() throws Exception {
        boolean[][] cases = {{true, true}, {true, false}, {false, true}, {false, false}};
        for (boolean[] c : cases) {
            boolean audibleAlarm = c[0];
            boolean audibleWarning = c[1];
            PreferenceManager.getDefaultSharedPreferences(mContext).edit()
                    .putBoolean("AudibleAlarm", audibleAlarm)
                    .putBoolean("AudibleWarning", audibleWarning)
                    .commit();

            JSONObject json = mDataSource.buildAlarmStateJson(1000L, false);

            String msg = "AudibleAlarm=" + audibleAlarm + " AudibleWarning=" + audibleWarning;
            assertTrue(msg, json.getBoolean("audible_alarm_enabled"));
            assertTrue(msg, json.getBoolean("audible_warning_enabled"));
            assertEquals(msg, !audibleAlarm, json.getBoolean("vibrate_only_alerts"));
        }
    }

    @Test
    public void alarmState_echoesLatestAccelTiming() throws Exception {
        // Few samples, so the buffer does not fill and no analysis runs.
        mDataSource.onMessageReceived(messageEvent("/osd/accel_data",
                "{\"samples\":[1000,1001],\"seq\":41,\"sent_ms\":1700000000100}"));
        long before = System.currentTimeMillis();
        mDataSource.onMessageReceived(messageEvent("/osd/accel_data",
                "{\"samples\":[1002,1003],\"seq\":42,\"sent_ms\":1700000000200}"));
        long after = System.currentTimeMillis();
        // A non-accel message must not overwrite the accel timing.
        mDataSource.onMessageReceived(messageEvent("/osd/hr_data",
                "{\"hr\":70,\"seq\":7,\"sent_ms\":1700000000300}"));

        JSONObject json = mDataSource.buildAlarmStateJson(after + 5, true);

        assertEquals(42L, json.getLong("accel_seq"));
        assertEquals(1_700_000_000_200L, json.getLong("accel_sent_ms"));
        long receivedMs = json.getLong("phone_received_ms");
        assertTrue("phone_received_ms=" + receivedMs, receivedMs >= before && receivedMs <= after);
        assertEquals(after + 5, json.getLong("phone_sent_ms"));
    }

    @Test
    public void alarmState_accelWithoutTimingMetadata_echoesUnknown() throws Exception {
        mDataSource.onMessageReceived(messageEvent("/osd/accel_data",
                "{\"samples\":[1000,1001],\"seq\":41,\"sent_ms\":1700000000100}"));
        mDataSource.onMessageReceived(messageEvent("/osd/accel_data", "{\"samples\":[1002]}"));

        JSONObject json = mDataSource.buildAlarmStateJson(1000L, true);

        assertEquals(-1L, json.getLong("accel_seq"));
        assertEquals(-1L, json.getLong("accel_sent_ms"));
        assertEquals(-1L, json.getLong("phone_received_ms"));
    }

    @Test
    public void alarmState_beforeAnyAccelData_echoesUnknown() throws Exception {
        JSONObject json = mDataSource.buildAlarmStateJson(1000L, true);
        assertEquals(-1L, json.getLong("accel_seq"));
        assertEquals(-1L, json.getLong("accel_sent_ms"));
        assertEquals(-1L, json.getLong("phone_received_ms"));
    }
}
