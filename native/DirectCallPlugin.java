package com.suraj.wpphone;

import android.Manifest;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@CapacitorPlugin(name = "DirectCall")
public class DirectCallPlugin extends Plugin {
    private final ExecutorService ioExec = Executors.newSingleThreadExecutor();
    @PluginMethod
    public void requestDefaultDialer(PluginCall call) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                RoleManager rm = (RoleManager) getContext().getSystemService(Context.ROLE_SERVICE);
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_DIALER) && !rm.isRoleHeld(RoleManager.ROLE_DIALER)) {
                    Intent intent = rm.createRequestRoleIntent(RoleManager.ROLE_DIALER);
                    getActivity().startActivityForResult(intent, 2091);
                }
            } else {
                Intent intent = new Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER);
                intent.putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, getContext().getPackageName());
                getActivity().startActivityForResult(intent, 2091);
            }
            JSObject ret = new JSObject();
            ret.put("requested", true);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("Could not request default dialer: " + e.getMessage());
        }
    }

    @PluginMethod
    public void requestNotificationPermission(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(getContext(), Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(getActivity(), new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1093);
            }
        }
        JSObject ret = new JSObject();
        ret.put("ok", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void syncPrefs(PluginCall call) {
        String blocked = call.getString("blocked", "");
        boolean flip = call.getBoolean("flipSilence", true);
        String replies = call.getString("quickReplies", "Call you back shortly|Busy right now");
        SharedPreferences sp = getContext().getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
        sp.edit()
            .putString("blocked_csv", blocked != null ? blocked : "")
            .putBoolean("flip_silence", flip)
            .putString("quick_replies", replies != null ? replies : "")
            .apply();
        JSObject ret = new JSObject();
        ret.put("saved", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void popInCallNotes(PluginCall call) {
        SharedPreferences sp = getContext().getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
        String json = sp.getString("incall_notes_json", "");
        if (json != null && !json.isEmpty()) {
            sp.edit().remove("incall_notes_json").apply();
        }
        JSObject ret = new JSObject();
        ret.put("notesJson", json != null ? json : "");
        call.resolve(ret);
    }

    @PluginMethod
    public void call(PluginCall call) {
        String number = call.getString("number", "");
        int simSlot = call.getInt("simSlot", 1);
        if (number == null || number.trim().isEmpty()) {
            call.reject("Number required");
            return;
        }
        String clean = number.trim();
        if (ContextCompat.checkSelfPermission(getContext(), Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(getActivity(), new String[]{Manifest.permission.CALL_PHONE, Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE}, 1091);
            Intent dialIntent = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(clean)));
            dialIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(dialIntent);
            JSObject ret = new JSObject();
            ret.put("mode", "permission_requested");
            call.resolve(ret);
            return;
        }
        Intent callIntent = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(clean)));
        callIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (ContextCompat.checkSelfPermission(getContext(), Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                TelecomManager tm = (TelecomManager) getContext().getSystemService(Context.TELECOM_SERVICE);
                if (tm != null) {
                    List<PhoneAccountHandle> accounts = tm.getCallCapablePhoneAccounts();
                    int idx = Math.max(0, simSlot - 1);
                    if (accounts != null && idx < accounts.size()) {
                        callIntent.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, accounts.get(idx));
                    }
                }
            }
        } catch (Exception ignored) {}
        getContext().startActivity(callIntent);
        JSObject ret = new JSObject();
        ret.put("mode", "direct_call");
        call.resolve(ret);
    }

    @PluginMethod
    public void getCallLogs(PluginCall call) {
        int limit = call.getInt("limit", 100);
        if (ContextCompat.checkSelfPermission(getContext(), Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(getActivity(), new String[]{Manifest.permission.READ_CALL_LOG}, 1092);
            JSObject ret = new JSObject();
            ret.put("logs", new JSArray());
            call.resolve(ret);
            return;
        }
        ioExec.execute(() -> {
        JSArray logs = new JSArray();
        Cursor cursor = null;
        try {
            cursor = getContext().getContentResolver().query(
                CallLog.Calls.CONTENT_URI,
                new String[]{CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION},
                null, null, CallLog.Calls.DATE + " DESC"
            );
            if (cursor != null) {
                int count = 0;
                while (cursor.moveToNext() && count < limit) {
                    String name = cursor.getString(0);
                    String number = cursor.getString(1);
                    int typeCode = cursor.getInt(2);
                    long date = cursor.getLong(3);
                    long duration = cursor.getLong(4);
                    String type = "outgoing";
                    if (typeCode == CallLog.Calls.INCOMING_TYPE) type = "incoming";
                    else if (typeCode == CallLog.Calls.MISSED_TYPE || typeCode == CallLog.Calls.REJECTED_TYPE) type = "missed";

                    JSObject obj = new JSObject();
                    obj.put("name", name != null ? name : "");
                    obj.put("number", number != null ? number : "");
                    obj.put("type", type);
                    obj.put("date", date);
                    obj.put("duration", duration);
                    logs.put(obj);
                    count++;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        JSObject ret = new JSObject();
        ret.put("logs", logs);
        call.resolve(ret);
        });
    }

    @PluginMethod
    public void saveContact(PluginCall call) {
        String number = call.getString("number", "");
        String name = call.getString("name", "");
        Intent intent = new Intent(ContactsContract.Intents.Insert.ACTION);
        intent.setType(ContactsContract.RawContacts.CONTENT_TYPE);
        if (number != null && !number.isEmpty()) intent.putExtra(ContactsContract.Intents.Insert.PHONE, number);
        if (name != null && !name.isEmpty()) intent.putExtra(ContactsContract.Intents.Insert.NAME, name);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(intent);
        JSObject ret = new JSObject();
        ret.put("opened", true);
        call.resolve(ret);
    }
}
