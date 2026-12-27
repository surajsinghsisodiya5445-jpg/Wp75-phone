package com.suraj.wpphone;

import android.content.Intent;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;
import android.telecom.VideoProfile;

public class WpInCallService extends InCallService {
    public static WpInCallService instance;
    public static Call currentCall;
    public static CallStateListener listener;
    public static boolean isMuted = false;
    public static boolean isSpeaker = false;

    public interface CallStateListener {
        void onCallStateChanged(Call call, int state);
        void onCallRemoved();
    }

    private final Call.Callback callCallback = new Call.Callback() {
        @Override
        public void onStateChanged(Call call, int state) {
            super.onStateChanged(call, state);
            if (listener != null) {
                listener.onCallStateChanged(call, state);
            }
            if (state == Call.STATE_DISCONNECTED) {
                if (listener != null) listener.onCallRemoved();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        instance = null;
        currentCall = null;
    }

    @Override
    public void onCallAdded(Call call) {
        super.onCallAdded(call);
        currentCall = call;
        isMuted = false;
        isSpeaker = false;
        call.registerCallback(callCallback);

        Intent intent = new Intent(this, WpInCallActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);

        if (listener != null) {
            listener.onCallStateChanged(call, call.getState());
        }
    }

    @Override
    public void onCallRemoved(Call call) {
        super.onCallRemoved(call);
        call.unregisterCallback(callCallback);
        if (currentCall == call) {
            currentCall = null;
        }
        if (listener != null) {
            listener.onCallRemoved();
        }
    }

    public static void answerCall() {
        if (currentCall != null) {
            currentCall.answer(VideoProfile.STATE_AUDIO_ONLY);
        }
    }

    public static void endOrRejectCall() {
        if (currentCall != null) {
            if (currentCall.getState() == Call.STATE_RINGING) {
                currentCall.reject(false, null);
            } else {
                currentCall.disconnect();
            }
        }
    }

    public static boolean toggleMute() {
        if (instance != null) {
            isMuted = !isMuted;
            instance.setMuted(isMuted);
        }
        return isMuted;
    }

    public static boolean toggleSpeaker() {
        if (instance != null) {
            isSpeaker = !isSpeaker;
            instance.setAudioRoute(isSpeaker ? CallAudioState.ROUTE_SPEAKER : CallAudioState.ROUTE_EARPIECE);
        }
        return isSpeaker;
    }

    public static boolean toggleHold() {
        if (currentCall == null) return false;
        if (currentCall.getState() == Call.STATE_HOLDING) {
            currentCall.unhold();
            return false;
        } else {
            currentCall.hold();
            return true;
        }
    }
}
