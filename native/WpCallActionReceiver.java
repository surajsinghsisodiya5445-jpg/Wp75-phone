package com.suraj.wpphone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class WpCallActionReceiver extends BroadcastReceiver {
    public static final String ACTION_ANSWER = "com.suraj.wpphone.ACTION_ANSWER";
    public static final String ACTION_DECLINE = "com.suraj.wpphone.ACTION_DECLINE";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        if (ACTION_ANSWER.equals(act)) {
            WpInCallService.answerCall();
            Intent ui = new Intent(context, WpInCallActivity.class);
            ui.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            context.startActivity(ui);
        } else if (ACTION_DECLINE.equals(act)) {
            WpInCallService.endOrRejectCall();
        }
    }
}
