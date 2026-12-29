package com.suraj.wpphone;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.ContactsContract;
import android.speech.tts.TextToSpeech;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;
import android.telecom.TelecomManager;
import android.telecom.VideoProfile;
import androidx.core.app.NotificationCompat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class WpInCallService extends InCallService implements SensorEventListener {
    public static WpInCallService instance;
    public static final List<Call> activeCalls = new ArrayList<>();
    public static Call currentCall;
    public static CallStateListener listener;
    public static boolean isMuted = false;
    public static boolean isVoiceFocusOn = true;

    private static final String CH_INCOMING = "wp_call_incoming";
    private static final String CH_ONGOING = "wp_call_ongoing_v2";
    private static final int NOTIF_ID = 7501;

    private long activeCallStartMs = 0L;
    private int lastKnownState = -1;

    // Flip-to-Silence & Raise-to-Answer
    private SensorManager sensorManager;
    private Sensor accelSensor;
    private Sensor proxSensor;
    private boolean flipArmed = false;
    private boolean flipListening = false;
    private boolean proxListening = false;
    private boolean isPhoneUpright = false;
    private boolean raiseArmed = false;
    private boolean currentCallWasOutgoing = false;
    private boolean currentCallWasIncoming = false;
    private static boolean pendingAnswerSpeaker = false;
    private boolean manualTorchOn = false;
    private boolean pocketCovered = false;
    private boolean activeProxListening = false;
    private static boolean manualAudioOverride = false;
    private boolean pendingAutoSpeaker = false;
    private int lastKnownAudioRoute = CallAudioState.ROUTE_EARPIECE;
    private int savedRingVol = -1;
    private int currentRampVol = -1;
    private boolean ringRampActive = false;

    // Repeat Caller Bypass (last 10 digits -> last ring timestamp)
    private static final Map<String, Long> recentIncomingTs = new HashMap<>();

    // Flashlight Alert on Incoming Call
    private final Handler serviceHandler = new Handler(Looper.getMainLooper());
    private CameraManager cameraManager;
    private String backCameraId = null;
    private boolean flashLoopActive = false;
    private boolean torchOn = false;

    // Caller Name Voice Announcement (TTS)
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private String pendingAnnounceText = null;

    public interface CallStateListener {
        void onCallStateChanged(Call call, int state);
        void onAudioStateChanged(boolean muted, int route);
        void onCallRemoved();
    }

    private final Runnable flashRunnable = new Runnable() {
        @Override
        public void run() {
            if (!flashLoopActive || currentCall == null || currentCall.getState() != Call.STATE_RINGING) {
                stopFlashAlert();
                return;
            }
            setTorch(!torchOn);
            serviceHandler.postDelayed(this, torchOn ? 220L : 520L);
        }
    };

    private final Runnable autoAnswerRunnable = new Runnable() {
        @Override
        public void run() {
            if (currentCall != null && currentCall.getState() == Call.STATE_RINGING) {
                CallAudioState st = getCallAudioState();
                int route = st != null ? st.getRoute() : 0;
                int mask = st != null ? st.getSupportedRouteMask() : 0;
                boolean hasHeadset = (route == CallAudioState.ROUTE_BLUETOOTH || route == CallAudioState.ROUTE_WIRED_HEADSET
                    || (mask & CallAudioState.ROUTE_BLUETOOTH) != 0 || (mask & CallAudioState.ROUTE_WIRED_HEADSET) != 0);
                if (hasHeadset) {
                    answerCall();
                }
            }
        }
    };

    private final Runnable minuteMinderRunnable = new Runnable() {
        @Override
        public void run() {
            if (currentCall != null && currentCall.getState() == Call.STATE_ACTIVE) {
                if (prefs().getBoolean("minute_minder", false)) {
                    vibratePulseForce(22L);
                }
                serviceHandler.postDelayed(this, 5 * 60 * 1000L);
            }
        }
    };

    private final Runnable autoEndWarnRunnable = new Runnable() {
        @Override
        public void run() {
            if (currentCall != null && currentCall.getState() == Call.STATE_ACTIVE) {
                vibratePulseForce(60L);
                serviceHandler.postDelayed(() -> vibratePulseForce(60L), 180L);
            }
        }
    };

    private final Runnable autoEndRunnable = new Runnable() {
        @Override
        public void run() {
            if (currentCall != null && currentCall.getState() == Call.STATE_ACTIVE) {
                vibratePulseForce(90L);
                currentCall.disconnect();
            }
        }
    };

    // Feature #29: Debounced Auto-Speaker Off-Ear runnable (650ms debounce, zero flicker)
    private final Runnable offEarSpeakerRunnable = new Runnable() {
        @Override
        public void run() {
            if (currentCall == null || currentCall.getState() != Call.STATE_ACTIVE) return;
            if (manualAudioOverride || !prefs().getBoolean("auto_speaker_off_ear", false)) return;
            CallAudioState st = getCallAudioState();
            if (st == null) return;
            int mask = st.getSupportedRouteMask();
            if ((mask & CallAudioState.ROUTE_BLUETOOTH) != 0 || (mask & CallAudioState.ROUTE_WIRED_HEADSET) != 0) return;
            int want = pendingAutoSpeaker ? CallAudioState.ROUTE_SPEAKER : CallAudioState.ROUTE_EARPIECE;
            if (st.getRoute() != want) {
                try { setAudioRoute(want); } catch (Exception ignored) {}
            }
        }
    };

    // Feature #30: Gentle Ringtone Volume Ramp (Crescendo)
    private final Runnable ringRampRunnable = new Runnable() {
        @Override
        public void run() {
            if (!ringRampActive || currentCall == null || currentCall.getState() != Call.STATE_RINGING) {
                stopRingRampAndRestore();
                return;
            }
            try {
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                if (am != null && savedRingVol > 0 && currentRampVol < savedRingVol) {
                    currentRampVol++;
                    am.setStreamVolume(AudioManager.STREAM_RING, currentRampVol, 0);
                    if (currentRampVol < savedRingVol) {
                        serviceHandler.postDelayed(this, 850L);
                    }
                }
            } catch (Exception ignored) {}
        }
    };

    private final Call.Callback callCallback = new Call.Callback() {
        @Override
        public void onStateChanged(Call call, int state) {
            super.onStateChanged(call, state);
            if (state != Call.STATE_RINGING) {
                stopRingingHelpers();
            }
            if (state == Call.STATE_ACTIVE) {
                if (activeCallStartMs == 0L) activeCallStartMs = System.currentTimeMillis();
                if (lastKnownState != Call.STATE_ACTIVE) {
                    vibratePulse(35L);
                    manualAudioOverride = false;
                    CallAudioState curAudio = getCallAudioState();
                    int curMask = curAudio != null ? curAudio.getSupportedRouteMask() : 0;
                    boolean hasSmartHeadset = prefs().getBoolean("smart_audio_guard", true)
                        && ((curMask & CallAudioState.ROUTE_BLUETOOTH) != 0 || (curMask & CallAudioState.ROUTE_WIRED_HEADSET) != 0);
                    if (pendingAnswerSpeaker) {
                        pendingAnswerSpeaker = false;
                        manualAudioOverride = true;
                        try { setAudioRoute(CallAudioState.ROUTE_SPEAKER); } catch (Exception ignored) {}
                    } else if (hasSmartHeadset) {
                        try {
                            setAudioRoute((curMask & CallAudioState.ROUTE_BLUETOOTH) != 0
                                ? CallAudioState.ROUTE_BLUETOOTH
                                : CallAudioState.ROUTE_WIRED_HEADSET);
                        } catch (Exception ignored) {}
                    } else if (currentCallWasOutgoing && prefs().getBoolean("auto_speaker_out", false)) {
                        try { setAudioRoute(CallAudioState.ROUTE_SPEAKER); } catch (Exception ignored) {}
                    }
                    startActiveProxSensor();
                    if (currentCallWasIncoming && prefs().getBoolean("auto_mute_answer", false)) {
                        try { isMuted = true; setMuted(true); } catch (Exception ignored) {}
                    }
                    isVoiceFocusOn = prefs().getBoolean("voice_focus", isVoiceFocusOn);
                    applyVoiceFocus(isVoiceFocusOn);
                    serviceHandler.removeCallbacks(minuteMinderRunnable);
                    if (prefs().getBoolean("minute_minder", false)) {
                        serviceHandler.postDelayed(minuteMinderRunnable, 5 * 60 * 1000L);
                    }
                    serviceHandler.removeCallbacks(autoEndWarnRunnable);
                    serviceHandler.removeCallbacks(autoEndRunnable);
                    int limitMins = prefs().getInt("call_limit_mins", 0);
                    if (limitMins > 0) {
                        long limitMs = limitMins * 60L * 1000L;
                        if (limitMs > 12_000L) {
                            serviceHandler.postDelayed(autoEndWarnRunnable, limitMs - 10_000L);
                        }
                        serviceHandler.postDelayed(autoEndRunnable, limitMs);
                    }
                }
            } else if (state == Call.STATE_DISCONNECTED) {
                if (lastKnownState == Call.STATE_ACTIVE || lastKnownState == Call.STATE_DIALING) {
                    vibratePulse(45L);
                }
                stopActiveProxSensor();
                saveEndedCallMeta(call);
            }
            lastKnownState = state;

            if (call == currentCall) updateCallNotification(call, state);
            if (listener != null) listener.onCallStateChanged(call, state);

            if (state == Call.STATE_DISCONNECTED) {
                activeCalls.remove(call);
                if (currentCall == call) currentCall = activeCalls.isEmpty() ? null : activeCalls.get(0);
                if (currentCall == null) {
                    activeCallStartMs = 0L;
                    lastKnownState = -1;
                    stopRingingHelpers();
                    cancelCallNotification();
                    if (listener != null) listener.onCallRemoved();
                } else {
                    updateCallNotification(currentCall, currentCall.getState());
                    if (listener != null) listener.onCallStateChanged(currentCall, currentCall.getState());
                }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        DirectCallPlugin.installCrashHandler(this);
        instance = this;
        createChannels();
        initSensorsAndTorch();
        isVoiceFocusOn = prefs().getBoolean("voice_focus", true);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        stopRingingHelpers();
        serviceHandler.removeCallbacksAndMessages(null);
        shutdownTts();
        cancelCallNotification();
        activeCalls.clear();
        currentCall = null;
        activeCallStartMs = 0L;
        lastKnownState = -1;
        instance = null;
    }

    private void initSensorsAndTorch() {
        try {
            sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
            if (sensorManager != null) {
                accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                proxSensor = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
            }
        } catch (Exception ignored) {}

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                cameraManager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
                if (cameraManager != null) {
                    for (String id : cameraManager.getCameraIdList()) {
                        CameraCharacteristics cc = cameraManager.getCameraCharacteristics(id);
                        Boolean hasFlash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                        Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                        if (Boolean.TRUE.equals(hasFlash) && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                            backCameraId = id;
                            break;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
    }

    private void vibratePulse(long ms) {
        if (!prefs().getBoolean("vibrate_connect", true)) return;
        vibratePulseForce(ms);
    }

    private void vibratePulseForce(long ms) {
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                v.vibrate(ms);
            }
        } catch (Exception ignored) {}
    }

    // ===== FLIP TO SILENCE =====
    private void startFlipToSilence() {
        boolean wantFlip = prefs().getBoolean("flip_silence", true);
        boolean wantRaise = prefs().getBoolean("raise_to_answer", false);
        boolean wantPocket = prefs().getBoolean("pocket_shield", true);
        if ((!wantFlip && !wantRaise && !wantPocket) || sensorManager == null) return;
        if ((wantFlip || wantRaise || wantPocket) && !flipListening && accelSensor != null) {
            flipArmed = false;
            isPhoneUpright = false;
            raiseArmed = false;
            pocketCovered = false;
            flipListening = true;
            try { sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_NORMAL); }
            catch (Exception ignored) { flipListening = false; }
        }
        if ((wantRaise || wantPocket) && !proxListening && proxSensor != null) {
            proxListening = true;
            try { sensorManager.registerListener(this, proxSensor, SensorManager.SENSOR_DELAY_NORMAL); }
            catch (Exception ignored) { proxListening = false; }
        }
    }

    private void stopFlipToSilence() {
        if ((!flipListening && !proxListening) || sensorManager == null) return;
        flipListening = false;
        proxListening = false;
        flipArmed = false;
        isPhoneUpright = false;
        raiseArmed = false;
        pocketCovered = false;
        if (!activeProxListening) {
            try { sensorManager.unregisterListener(this); } catch (Exception ignored) {}
        }
    }

    private void startActiveProxSensor() {
        if (!prefs().getBoolean("auto_speaker_off_ear", false) || sensorManager == null || proxSensor == null) return;
        if (activeProxListening) return;
        activeProxListening = true;
        try { sensorManager.registerListener(this, proxSensor, SensorManager.SENSOR_DELAY_NORMAL); }
        catch (Exception ignored) { activeProxListening = false; }
    }

    private void stopActiveProxSensor() {
        serviceHandler.removeCallbacks(offEarSpeakerRunnable);
        if (!activeProxListening) return;
        activeProxListening = false;
        if (!flipListening && !proxListening && sensorManager != null) {
            try { sensorManager.unregisterListener(this); } catch (Exception ignored) {}
        }
    }

    private void startRingRampIfEnabled() {
        if (!prefs().getBoolean("ring_ramp", false)) return;
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null || am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) return;
            int cur = am.getStreamVolume(AudioManager.STREAM_RING);
            if (cur <= 2) return;
            savedRingVol = cur;
            currentRampVol = 1;
            ringRampActive = true;
            am.setStreamVolume(AudioManager.STREAM_RING, currentRampVol, 0);
            serviceHandler.removeCallbacks(ringRampRunnable);
            serviceHandler.postDelayed(ringRampRunnable, 750L);
        } catch (Exception ignored) {}
    }

    private void stopRingRampAndRestore() {
        serviceHandler.removeCallbacks(ringRampRunnable);
        if (ringRampActive && savedRingVol > 0) {
            try {
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                if (am != null) am.setStreamVolume(AudioManager.STREAM_RING, savedRingVol, 0);
            } catch (Exception ignored) {}
        }
        ringRampActive = false;
        savedRingVol = -1;
        currentRampVol = -1;
    }

    private void saveEndedCallMeta(Call call) {
        try {
            String num = (call != null && call.getDetails() != null && call.getDetails().getHandle() != null)
                ? call.getDetails().getHandle().getSchemeSpecificPart() : "";
            long durSec = activeCallStartMs > 0L ? Math.max(0L, (System.currentTimeMillis() - activeCallStartMs) / 1000L) : 0L;
            prefs().edit()
                .putString("last_ended_num", num != null ? num : "")
                .putString("last_ended_name", quickLookupName(num))
                .putLong("last_ended_dur_sec", durSec)
                .putBoolean("last_ended_was_out", currentCallWasOutgoing)
                .putLong("last_ended_ts", System.currentTimeMillis())
                .apply();
        } catch (Exception ignored) {}
    }

    public static boolean isInPocket() {
        if (instance == null) return false;
        if (!instance.prefs().getBoolean("pocket_shield", true)) return false;
        return instance.pocketCovered && !instance.isPhoneUpright;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event == null || event.values == null || event.values.length == 0) return;
        if (currentCall == null) {
            stopFlipToSilence();
            stopActiveProxSensor();
            return;
        }
        int st = currentCall.getState();
        if (st == Call.STATE_RINGING) {
            if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER && event.values.length >= 3) {
                float y = event.values[1];
                float z = event.values[2];
                isPhoneUpright = (Math.abs(y) > 6.5f);
                if (prefs().getBoolean("flip_silence", true)) {
                    if (z > 6.0f) {
                        flipArmed = true;
                    } else if (flipArmed && z < -7.2f) {
                        silenceRinger(this);
                        stopFlashAlert();
                        stopFlipToSilence();
                    }
                }
            } else if (event.sensor.getType() == Sensor.TYPE_PROXIMITY) {
                float dist = event.values[0];
                float maxR = proxSensor != null ? proxSensor.getMaximumRange() : 5f;
                boolean near = dist < Math.min(3f, maxR);
                pocketCovered = near;
                if (!near) {
                    raiseArmed = true; // Uncovered -> armed for lift-to-ear
                } else if (raiseArmed && isPhoneUpright && prefs().getBoolean("raise_to_answer", false)) {
                    raiseArmed = false;
                    pocketCovered = false;
                    answerCall();
                }
            }
        } else if (st == Call.STATE_ACTIVE && activeProxListening && event.sensor.getType() == Sensor.TYPE_PROXIMITY) {
            float dist = event.values[0];
            float maxR = proxSensor != null ? proxSensor.getMaximumRange() : 5f;
            boolean nearEar = dist < Math.min(3f, maxR);
            pendingAutoSpeaker = !nearEar;
            serviceHandler.removeCallbacks(offEarSpeakerRunnable);
            serviceHandler.postDelayed(offEarSpeakerRunnable, 650L);
        } else {
            stopFlipToSilence();
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    // ===== FLASHLIGHT ALERT =====
    private void startFlashAlert() {
        if (!prefs().getBoolean("flash_alert", false) || backCameraId == null) return;
        if (flashLoopActive) return;
        flashLoopActive = true;
        serviceHandler.removeCallbacks(flashRunnable);
        serviceHandler.postDelayed(flashRunnable, 200L);
    }

    private void stopFlashAlert() {
        flashLoopActive = false;
        serviceHandler.removeCallbacks(flashRunnable);
        if (torchOn && !manualTorchOn) setTorch(false);
    }

    private void setTorch(boolean on) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || cameraManager == null || backCameraId == null) return;
        try {
            cameraManager.setTorchMode(backCameraId, on);
            torchOn = on;
        } catch (Exception e) {
            DirectCallPlugin.logNativeError(this, "WpInCallService.setTorch", e);
            torchOn = false;
        }
    }

    // ===== CALLER NAME ANNOUNCEMENT (TTS) =====
    private void announceCallerIfEnabled(String name) {
        if (!prefs().getBoolean("announce_caller", false)) return;
        if (name == null || name.trim().isEmpty()) return;
        final String spoken = "Incoming call from " + name.trim();
        try {
            if (tts == null) {
                pendingAnnounceText = spoken;
                tts = new TextToSpeech(this, status -> {
                    if (status == TextToSpeech.SUCCESS) {
                        ttsReady = true;
                        try { tts.setLanguage(new Locale("en", "IN")); } catch (Exception ignored) {}
                        if (pendingAnnounceText != null && currentCall != null && currentCall.getState() == Call.STATE_RINGING) {
                            speakNow(pendingAnnounceText);
                        }
                        pendingAnnounceText = null;
                    }
                });
            } else if (ttsReady) {
                speakNow(spoken);
            } else {
                pendingAnnounceText = spoken;
            }
        } catch (Exception ignored) {}
    }

    private void speakNow(String text) {
        try {
            if (tts != null && ttsReady) {
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "wp_caller_tts");
            }
        } catch (Exception ignored) {}
    }

    private void stopTts() {
        pendingAnnounceText = null;
        try { if (tts != null) tts.stop(); } catch (Exception ignored) {}
    }

    private void shutdownTts() {
        stopTts();
        try { if (tts != null) tts.shutdown(); } catch (Exception ignored) {}
        tts = null;
        ttsReady = false;
    }

    private void stopRingingHelpers() {
        serviceHandler.removeCallbacks(autoAnswerRunnable);
        stopRingRampAndRestore();
        stopFlipToSilence();
        stopFlashAlert();
        stopTts();
    }

    @Override
    public void onCallAudioStateChanged(CallAudioState audioState) {
        super.onCallAudioStateChanged(audioState);
        if (audioState != null) {
            isMuted = audioState.isMuted();
            int newRoute = audioState.getRoute();
            boolean wasHeadset = (lastKnownAudioRoute == CallAudioState.ROUTE_BLUETOOTH || lastKnownAudioRoute == CallAudioState.ROUTE_WIRED_HEADSET);
            if (wasHeadset && newRoute == CallAudioState.ROUTE_SPEAKER && !manualAudioOverride && prefs().getBoolean("smart_audio_guard", true)) {
                try { setAudioRoute(CallAudioState.ROUTE_EARPIECE); newRoute = CallAudioState.ROUTE_EARPIECE; } catch (Exception ignored) {}
            }
            lastKnownAudioRoute = newRoute;
            if (listener != null) {
                listener.onAudioStateChanged(audioState.isMuted(), newRoute);
            }
        }
    }

    public static void onUiVisibilityChanged(boolean uiVisible) {
        if (instance == null || currentCall == null) return;
        instance.updateCallNotification(currentCall, currentCall.getState());
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        NotificationChannel incoming = new NotificationChannel(CH_INCOMING, "Incoming Calls", NotificationManager.IMPORTANCE_HIGH);
        incoming.setSound(null, null);
        incoming.enableVibration(false);
        nm.createNotificationChannel(incoming);

        NotificationChannel ongoing = new NotificationChannel(CH_ONGOING, "Ongoing Calls", NotificationManager.IMPORTANCE_DEFAULT);
        ongoing.setSound(null, null);
        ongoing.enableVibration(false);
        ongoing.setShowBadge(false);
        ongoing.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ongoing);
    }

    private boolean isScreenLockedOrOff() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return true;
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) return true;
        } catch (Exception ignored) {}
        return false;
    }

    private String tail10(String num) {
        if (num == null) return "";
        String d = num.replaceAll("\\D", "");
        return d.length() > 10 ? d.substring(d.length() - 10) : d;
    }

    private boolean isPinnedVip(String num) {
        String t = tail10(num);
        if (t.isEmpty()) return false;
        String csv = prefs().getString("pinned_csv", "");
        if (csv == null || csv.isEmpty()) return false;
        for (String item : csv.split(",")) {
            if (t.equals(tail10(item))) return true;
        }
        return false;
    }

    private boolean isForeignNumber(String num) {
        if (num == null) return false;
        String clean = num.trim().replaceAll("[\\s\\-()]", "");
        if (!clean.startsWith("+")) return false;
        return !clean.startsWith("+91");
    }

    private boolean isSpamTelemarketerPrefix(String num) {
        if (num == null) return false;
        String d = num.replaceAll("\\D", "");
        if (d.startsWith("91") && d.length() > 10) d = d.substring(2);
        return d.startsWith("140") || d.startsWith("1600");
    }

    private boolean isNightQuietHours() {
        int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return (hr >= 23 || hr < 7);
    }

    private boolean checkAndRecordRepeatCaller(String num) {
        String t = tail10(num);
        if (t.isEmpty()) return false;
        long now = System.currentTimeMillis();
        if (recentIncomingTs.size() > 30) recentIncomingTs.clear();
        Long prev = recentIncomingTs.get(t);
        recentIncomingTs.put(t, now);
        return prev != null && (now - prev) <= 3 * 60 * 1000L;
    }

    private boolean isNumberBlocked(String num) {
        String t = tail10(num);
        if (t.isEmpty()) return false;
        String csv = prefs().getString("blocked_csv", "");
        if (csv == null || csv.isEmpty()) return false;
        for (String item : csv.split(",")) {
            if (t.equals(tail10(item))) return true;
        }
        return false;
    }

    private boolean isSavedContact(String num) {
        if (num == null || num.isEmpty()) return false;
        try {
            Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num));
            try (Cursor c = getContentResolver().query(uri, new String[]{ContactsContract.PhoneLookup._ID}, null, null, null)) {
                return c != null && c.moveToFirst();
            }
        } catch (Exception ignored) {}
        return false;
    }

    private String quickLookupName(String num) {
        if (num == null || num.isEmpty()) return "Unknown";
        try {
            Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num));
            try (Cursor c = getContentResolver().query(uri, new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    String name = c.getString(0);
                    if (name != null && !name.trim().isEmpty()) return name.trim();
                }
            }
        } catch (Exception ignored) {}
        return num;
    }

    public static String getSecondaryCallLabel() {
        if (instance == null || activeCalls.size() < 2) return null;
        for (Call c : activeCalls) {
            if (c != currentCall) {
                String num = (c.getDetails() != null && c.getDetails().getHandle() != null)
                    ? c.getDetails().getHandle().getSchemeSpecificPart() : "";
                String nm = isConference(c) ? "Conference" : instance.quickLookupName(num);
                String st = c.getState() == Call.STATE_HOLDING ? "On Hold"
                    : (c.getState() == Call.STATE_RINGING ? "Waiting" : "Active");
                return nm + " • " + st;
            }
        }
        return null;
    }

    private void updateCallNotification(Call call, int state) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        String num = "";
        if (call.getDetails() != null && call.getDetails().getHandle() != null) {
            num = call.getDetails().getHandle().getSchemeSpecificPart();
        }
        String title = isConference(call) ? "Conference Call" : quickLookupName(num);

        Intent fullIntent = new Intent(this, WpInCallActivity.class);
        fullIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent contentPi = PendingIntent.getActivity(this, 10, fullIntent, flags);

        boolean ringing = (state == Call.STATE_RINGING);
        boolean showHeadsUpPopup = ringing && !WpInCallActivity.isInForeground;
        String channel = showHeadsUpPopup ? CH_INCOMING : CH_ONGOING;

        PendingIntent ansPi = PendingIntent.getBroadcast(this, 11, new Intent(this, WpCallActionReceiver.class).setAction(WpCallActionReceiver.ACTION_ANSWER), flags);
        PendingIntent decPi = PendingIntent.getBroadcast(this, 12, new Intent(this, WpCallActionReceiver.class).setAction(WpCallActionReceiver.ACTION_DECLINE), flags);
        PendingIntent endPi = PendingIntent.getBroadcast(this, 13, new Intent(this, WpCallActionReceiver.class).setAction(WpCallActionReceiver.ACTION_DECLINE), flags);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                Person caller = new Person.Builder()
                    .setName(title)
                    .setImportant(true)
                    .build();

                Notification.Builder nb = new Notification.Builder(this, channel)
                    .setSmallIcon(android.R.drawable.sym_action_call)
                    .setContentIntent(contentPi)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setCategory(Notification.CATEGORY_CALL)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setColor(Color.parseColor("#16A34A"))
                    .setColorized(true);

                if (ringing) {
                    nb.setStyle(Notification.CallStyle.forIncomingCall(caller, decPi, ansPi));
                    if (isScreenLockedOrOff()) {
                        nb.setFullScreenIntent(contentPi, true);
                    }
                } else {
                    nb.setStyle(Notification.CallStyle.forOngoingCall(caller, endPi));
                    if (state == Call.STATE_ACTIVE && activeCallStartMs > 0L) {
                        nb.setUsesChronometer(true);
                        nb.setWhen(activeCallStartMs);
                    }
                }
                Notification built = nb.build();
                built.flags |= Notification.FLAG_ONGOING_EVENT | Notification.FLAG_NO_CLEAR;
                nm.notify(NOTIF_ID, built);
                return;
            } catch (Exception ignored) {}
        }

        NotificationCompat.Builder nb = new NotificationCompat.Builder(this, channel)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(title)
            .setContentText(ringing ? "Incoming call..." : (state == Call.STATE_HOLDING ? "On hold • Tap to return" : "Tap to return to call"))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(!showHeadsUpPopup)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(Color.parseColor("#16A34A"))
            .setColorized(true)
            .setContentIntent(contentPi)
            .setPriority(showHeadsUpPopup ? NotificationCompat.PRIORITY_MAX : NotificationCompat.PRIORITY_DEFAULT);

        if (ringing) {
            if (isScreenLockedOrOff()) nb.setFullScreenIntent(contentPi, true);
            nb.addAction(0, "Answer", ansPi);
            nb.addAction(0, "Decline", decPi);
        } else {
            if (state == Call.STATE_ACTIVE && activeCallStartMs > 0L) {
                nb.setUsesChronometer(true);
                nb.setWhen(activeCallStartMs);
            }
            nb.addAction(0, "End Call", endPi);
        }
        try {
            Notification built = nb.build();
            built.flags |= Notification.FLAG_ONGOING_EVENT | Notification.FLAG_NO_CLEAR;
            nm.notify(NOTIF_ID, built);
        } catch (Exception ignored) {}
    }

    private void cancelCallNotification() {
        serviceHandler.removeCallbacks(minuteMinderRunnable);
        serviceHandler.removeCallbacks(autoEndWarnRunnable);
        serviceHandler.removeCallbacks(autoEndRunnable);
        stopActiveProxSensor();
        stopRingRampAndRestore();
        pendingAnswerSpeaker = false;
        manualAudioOverride = false;
        if (manualTorchOn) {
            manualTorchOn = false;
            setTorch(false);
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Exception ignored) {}
    }

    @Override
    public void onCallAdded(Call call) {
        super.onCallAdded(call);
        String num = "";
        if (call.getDetails() != null && call.getDetails().getHandle() != null) {
            num = call.getDetails().getHandle().getSchemeSpecificPart();
        }
        boolean ringing = (call.getState() == Call.STATE_RINGING);
        boolean isRepeat = ringing && checkAndRecordRepeatCaller(num);
        boolean allowRepeatBypass = prefs().getBoolean("repeat_bypass", true) && isRepeat;

        if (ringing) {
            if (isNumberBlocked(num)) {
                call.reject(false, null);
                return;
            }
            if (prefs().getBoolean("spam_prefix_guard", true) && isSpamTelemarketerPrefix(num) && !isSavedContact(num)) {
                call.reject(false, null);
                return;
            }
            if (prefs().getBoolean("block_foreign", false) && !allowRepeatBypass && isForeignNumber(num) && !isSavedContact(num)) {
                call.reject(false, null);
                return;
            }
            if (prefs().getBoolean("block_unknown", false) && !allowRepeatBypass && !isSavedContact(num)) {
                call.reject(false, null);
                return;
            }
        }
        if (!activeCalls.contains(call)) activeCalls.add(call);
        currentCall = call;
        isMuted = false;
        currentCallWasIncoming = ringing;
        currentCallWasOutgoing = !ringing;
        lastKnownState = call.getState();
        activeCallStartMs = (call.getState() == Call.STATE_ACTIVE) ? System.currentTimeMillis() : 0L;
        call.registerCallback(callCallback);

        if (ringing) {
            boolean quietNow = prefs().getBoolean("quiet_hours", false) && isNightQuietHours() && !isPinnedVip(num) && !allowRepeatBypass;
            if (quietNow) {
                serviceHandler.postDelayed(() -> silenceRinger(this), 250L);
            } else {
                startFlipToSilence();
                startRingRampIfEnabled();
                startFlashAlert();
                announceCallerIfEnabled(quickLookupName(num));
            }
            if (prefs().getBoolean("auto_answer_bt", false)) {
                serviceHandler.removeCallbacks(autoAnswerRunnable);
                serviceHandler.postDelayed(autoAnswerRunnable, 3000L);
            }
        }

        boolean shouldOpenFullScreen = !ringing
            || isScreenLockedOrOff()
            || MainActivity.isAppForeground
            || WpInCallActivity.isInForeground;

        if (shouldOpenFullScreen) {
            WpInCallActivity.isInForeground = true;
            updateCallNotification(call, call.getState());
            Intent intent = new Intent(this, WpInCallActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            try { startActivity(intent); } catch (Exception e) { DirectCallPlugin.logNativeError(this, "WpInCallService.launchUI", e); }
        } else {
            updateCallNotification(call, call.getState());
        }

        if (listener != null) listener.onCallStateChanged(call, call.getState());
    }

    @Override
    public void onCallRemoved(Call call) {
        super.onCallRemoved(call);
        call.unregisterCallback(callCallback);
        activeCalls.remove(call);
        if (currentCall == call) currentCall = activeCalls.isEmpty() ? null : activeCalls.get(0);
        if (currentCall == null) {
            activeCallStartMs = 0L;
            lastKnownState = -1;
            stopRingingHelpers();
            cancelCallNotification();
            if (listener != null) listener.onCallRemoved();
        } else {
            updateCallNotification(currentCall, currentCall.getState());
            if (listener != null) listener.onCallStateChanged(currentCall, currentCall.getState());
        }
    }

    public static boolean isConference(Call call) {
        if (call == null || call.getDetails() == null) return false;
        return call.getDetails().hasProperty(Call.Details.PROPERTY_CONFERENCE) || (call.getChildren() != null && !call.getChildren().isEmpty());
    }

    public static void answerCall() {
        if (instance != null) instance.stopRingingHelpers();
        if (currentCall != null) currentCall.answer(VideoProfile.STATE_AUDIO_ONLY);
    }

    public static void answerOnSpeaker() {
        pendingAnswerSpeaker = true;
        if (instance != null) instance.stopRingingHelpers();
        if (currentCall != null) currentCall.answer(VideoProfile.STATE_AUDIO_ONLY);
    }

    public static boolean toggleManualTorch() {
        if (instance == null || instance.backCameraId == null) return false;
        instance.stopFlashAlert();
        boolean next = !instance.manualTorchOn;
        instance.manualTorchOn = next;
        instance.setTorch(next);
        return instance.manualTorchOn && instance.torchOn;
    }

    public static boolean isManualTorchOn() {
        return instance != null && instance.manualTorchOn && instance.torchOn;
    }

    public static int getSupportedRouteMask() {
        if (instance == null || instance.getCallAudioState() == null) {
            return CallAudioState.ROUTE_EARPIECE | CallAudioState.ROUTE_SPEAKER;
        }
        return instance.getCallAudioState().getSupportedRouteMask();
    }

    public static void setSpecificAudioRoute(int route) {
        manualAudioOverride = true;
        if (instance != null) {
            try { instance.setAudioRoute(route); } catch (Exception e) { DirectCallPlugin.logNativeError(instance, "WpInCallService.setRoute", e); }
        }
    }

    public static void silenceRinger(Context ctx) {
        if (instance != null) {
            instance.stopFlashAlert();
            instance.stopTts();
        }
        try {
            TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
            if (tm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) tm.silenceRinger();
        } catch (Exception e) {
            DirectCallPlugin.logNativeError(ctx, "WpInCallService.silenceRinger", e);
        }
    }

    public static void endOrRejectCall() {
        if (instance != null) instance.stopRingingHelpers();
        if (currentCall != null) {
            if (currentCall.getState() == Call.STATE_RINGING) currentCall.reject(false, null);
            else currentCall.disconnect();
        }
    }

    public static void rejectWithMessage(String msg) {
        if (instance != null) instance.stopRingingHelpers();
        if (currentCall != null && currentCall.getState() == Call.STATE_RINGING) currentCall.reject(true, msg);
    }

    public static void sendDtmf(char digit) {
        if (currentCall != null) {
            currentCall.playDtmfTone(digit);
            currentCall.stopDtmfTone();
        }
    }

    public static boolean toggleVoiceFocus() {
        isVoiceFocusOn = !isVoiceFocusOn;
        if (instance != null) {
            instance.prefs().edit().putBoolean("voice_focus", isVoiceFocusOn).apply();
            instance.applyVoiceFocus(isVoiceFocusOn);
        }
        return isVoiceFocusOn;
    }

    public void applyVoiceFocus(boolean enable) {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.setParameters(enable ? "noise_suppression=on" : "noise_suppression=off");
                am.setParameters(enable ? "voice_clarity=on" : "voice_clarity=off");
            }
        } catch (Exception e) {
            DirectCallPlugin.logNativeError(this, "WpInCallService.voiceFocus", e);
        }
    }

    public static boolean toggleMute() {
        if (instance != null) { isMuted = !isMuted; instance.setMuted(isMuted); }
        return isMuted;
    }

    public static String cycleAudioRoute() {
        manualAudioOverride = true;
        if (instance == null) return "speaker";
        CallAudioState st = instance.getCallAudioState();
        if (st == null) return "speaker";
        int cur = st.getRoute();
        int mask = st.getSupportedRouteMask();
        boolean hasBt = (mask & CallAudioState.ROUTE_BLUETOOTH) != 0;
        if (cur == CallAudioState.ROUTE_EARPIECE || cur == CallAudioState.ROUTE_WIRED_HEADSET) {
            instance.setAudioRoute(CallAudioState.ROUTE_SPEAKER);
            return "speaker";
        } else if (cur == CallAudioState.ROUTE_SPEAKER && hasBt) {
            instance.setAudioRoute(CallAudioState.ROUTE_BLUETOOTH);
            return "bluetooth";
        } else {
            instance.setAudioRoute(CallAudioState.ROUTE_EARPIECE);
            return "earpiece";
        }
    }

    public static boolean toggleHold() {
        if (currentCall == null) return false;
        if (currentCall.getState() == Call.STATE_HOLDING) { currentCall.unhold(); return false; }
        else { currentCall.hold(); return true; }
    }

    public static boolean hasSecondCall() { return activeCalls.size() > 1; }

    public static void swapCalls() {
        if (activeCalls.size() < 2) return;
        int idx = activeCalls.indexOf(currentCall);
        Call next = activeCalls.get((idx + 1) % activeCalls.size());
        if (instance != null && instance.prefs().getBoolean("safe_swap_mute", false) && !isMuted) {
            isMuted = true;
            try { instance.setMuted(true); } catch (Exception ignored) {}
        }
        if (currentCall != null && currentCall.getState() == Call.STATE_ACTIVE) currentCall.hold();
        currentCall = next;
        if (currentCall.getState() == Call.STATE_HOLDING) currentCall.unhold();
        if (listener != null) listener.onCallStateChanged(currentCall, currentCall.getState());
    }

    public static boolean mergeCalls() {
        if (activeCalls.size() < 2 || currentCall == null) return false;
        List<Call> conf = currentCall.getConferenceableCalls();
        if (conf != null && !conf.isEmpty()) {
            currentCall.conference(conf.get(0));
            return true;
        }
        for (Call other : activeCalls) {
            if (other != currentCall) {
                try { currentCall.conference(other); return true; } catch (Exception ignored) {}
            }
        }
        return false;
    }
}
