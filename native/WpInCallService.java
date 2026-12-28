package com.suraj.wpphone;

import android.app.KeyguardManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.ContactsContract;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;
import android.telecom.TelecomManager;
import android.telecom.VideoProfile;
import androidx.core.app.NotificationCompat;
import java.util.ArrayList;
import java.util.List;

public class WpInCallService extends InCallService {
    public static WpInCallService instance;
    public static final List<Call> activeCalls = new ArrayList<>();
    public static Call currentCall;
    public static CallStateListener listener;
    public static boolean isMuted = false;

    private static final String CH_INCOMING = "wp_call_incoming";
    private static final String CH_ONGOING = "wp_call_ongoing";
    private static final int NOTIF_ID = 7501;

    public interface CallStateListener {
        void onCallStateChanged(Call call, int state);
        void onAudioStateChanged(boolean muted, int route);
        void onCallRemoved();
    }

    private final Call.Callback callCallback = new Call.Callback() {
        @Override
        public void onStateChanged(Call call, int state) {
            super.onStateChanged(call, state);
            if (call == currentCall) updateCallNotification(call, state);
            if (listener != null) listener.onCallStateChanged(call, state);
            if (state == Call.STATE_DISCONNECTED) {
                activeCalls.remove(call);
                if (currentCall == call) currentCall = activeCalls.isEmpty() ? null : activeCalls.get(0);
                if (currentCall == null) {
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
        instance = this;
        createChannels();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        cancelCallNotification();
        activeCalls.clear();
        currentCall = null;
        instance = null;
    }

    @Override
    public void onCallAudioStateChanged(CallAudioState audioState) {
        super.onCallAudioStateChanged(audioState);
        if (audioState != null) {
            isMuted = audioState.isMuted();
            if (listener != null) {
                listener.onAudioStateChanged(audioState.isMuted(), audioState.getRoute());
            }
        }
    }

    /**
     * Called by WpInCallActivity onResume / onPause.
     * - When full-screen call UI is visible: downgrade to silent CH_ONGOING so no grey heads-up popup covers the caller name.
     * - When user leaves to another app during a ringing call: show the useful CH_INCOMING heads-up popup!
     */
    public static void onUiVisibilityChanged(boolean uiVisible) {
        if (instance == null || currentCall == null) return;
        instance.updateCallNotification(currentCall, currentCall.getState());
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        NotificationChannel incoming = new NotificationChannel(CH_INCOMING, "Incoming Calls", NotificationManager.IMPORTANCE_HIGH);
        incoming.setSound(null, null); // System telecom plays the real ringtone
        incoming.enableVibration(false);
        nm.createNotificationChannel(incoming);

        NotificationChannel ongoing = new NotificationChannel(CH_ONGOING, "Ongoing Calls", NotificationManager.IMPORTANCE_LOW);
        ongoing.setSound(null, null);
        ongoing.enableVibration(false);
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

    private boolean isNumberBlocked(String num) {
        String t = tail10(num);
        if (t.isEmpty()) return false;
        SharedPreferences sp = getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
        String csv = sp.getString("blocked_csv", "");
        if (csv == null || csv.isEmpty()) return false;
        for (String item : csv.split(",")) {
            if (t.equals(tail10(item))) return true;
        }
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

    private void updateCallNotification(Call call, int state) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        String num = "";
        if (call.getDetails() != null && call.getDetails().getHandle() != null) {
            num = call.getDetails().getHandle().getSchemeSpecificPart();
        }
        String title = isConference(call) ? "Conference Call" : quickLookupName(num);

        Intent fullIntent = new Intent(this, WpInCallActivity.class);
        fullIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent contentPi = PendingIntent.getActivity(this, 10, fullIntent, flags);

        boolean ringing = (state == Call.STATE_RINGING);
        // Only pop up heads-up banner if ringing AND our full-screen call screen is NOT already open!
        boolean showHeadsUpPopup = ringing && !WpInCallActivity.isInForeground;

        String channel = showHeadsUpPopup ? CH_INCOMING : CH_ONGOING;
        NotificationCompat.Builder nb = new NotificationCompat.Builder(this, channel)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(title)
            .setContentText(ringing ? "Incoming call..." : (state == Call.STATE_HOLDING ? "On hold • Tap to return" : "Tap to return to call"))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(!showHeadsUpPopup)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(contentPi)
            .setPriority(showHeadsUpPopup ? NotificationCompat.PRIORITY_MAX : NotificationCompat.PRIORITY_LOW);

        if (ringing) {
            // Only attach fullScreenIntent when screen is locked/off; otherwise user gets clean popup in other apps
            if (isScreenLockedOrOff()) {
                nb.setFullScreenIntent(contentPi, true);
            }
            PendingIntent ansPi = PendingIntent.getBroadcast(this, 11, new Intent(this, WpCallActionReceiver.class).setAction(WpCallActionReceiver.ACTION_ANSWER), flags);
            PendingIntent decPi = PendingIntent.getBroadcast(this, 12, new Intent(this, WpCallActionReceiver.class).setAction(WpCallActionReceiver.ACTION_DECLINE), flags);
            nb.addAction(0, "Answer", ansPi);
            nb.addAction(0, "Decline", decPi);
        } else {
            PendingIntent endPi = PendingIntent.getBroadcast(this, 13, new Intent(this, WpCallActionReceiver.class).setAction(WpCallActionReceiver.ACTION_DECLINE), flags);
            nb.addAction(0, "End Call", endPi);
        }
        try { nm.notify(NOTIF_ID, nb.build()); } catch (Exception ignored) {}
    }

    private void cancelCallNotification() {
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
        if (call.getState() == Call.STATE_RINGING && isNumberBlocked(num)) {
            call.reject(false, null);
            return;
        }
        if (!activeCalls.contains(call)) activeCalls.add(call);
        currentCall = call;
        isMuted = false;
        call.registerCallback(callCallback);

        boolean ringing = (call.getState() == Call.STATE_RINGING);
        boolean shouldOpenFullScreen = !ringing
            || isScreenLockedOrOff()
            || MainActivity.isAppForeground
            || WpInCallActivity.isInForeground;

        if (shouldOpenFullScreen) {
            // Mark foreground intent first so notification stays silent instead of popping a grey box over our UI
            WpInCallActivity.isInForeground = true;
            updateCallNotification(call, call.getState());
            Intent intent = new Intent(this, WpInCallActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            try { startActivity(intent); } catch (Exception ignored) {}
        } else {
            // User is actively inside another app (WhatsApp, YouTube, etc.): show heads-up pop-up instead of interrupting!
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

    public static void answerCall() { if (currentCall != null) currentCall.answer(VideoProfile.STATE_AUDIO_ONLY); }

    public static void silenceRinger(Context ctx) {
        try {
            TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
            if (tm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) tm.silenceRinger();
        } catch (Exception ignored) {}
    }

    public static void endOrRejectCall() {
        if (currentCall != null) {
            if (currentCall.getState() == Call.STATE_RINGING) currentCall.reject(false, null);
            else currentCall.disconnect();
        }
    }

    public static void rejectWithMessage(String msg) {
        if (currentCall != null && currentCall.getState() == Call.STATE_RINGING) currentCall.reject(true, msg);
    }

    public static void sendDtmf(char digit) {
        if (currentCall != null) {
            currentCall.playDtmfTone(digit);
            currentCall.stopDtmfTone();
        }
    }

    public static boolean toggleMute() {
        if (instance != null) { isMuted = !isMuted; instance.setMuted(isMuted); }
        return isMuted;
    }

    public static String cycleAudioRoute() {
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
