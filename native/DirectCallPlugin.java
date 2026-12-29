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
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
    public void isDefaultDialer(PluginCall call) {
        boolean isDef = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                RoleManager rm = (RoleManager) getContext().getSystemService(Context.ROLE_SERVICE);
                if (rm != null) isDef = rm.isRoleHeld(RoleManager.ROLE_DIALER);
            } else {
                TelecomManager tm = (TelecomManager) getContext().getSystemService(Context.TELECOM_SERVICE);
                if (tm != null) isDef = getContext().getPackageName().equals(tm.getDefaultDialerPackage());
            }
        } catch (Exception ignored) {}
        JSObject ret = new JSObject();
        ret.put("isDefault", isDef);
        call.resolve(ret);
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
        String pinned = call.getString("pinned", "");
        boolean flip = call.getBoolean("flipSilence", true);
        boolean blockUnknown = call.getBoolean("blockUnknown", false);
        boolean spamPrefix = call.getBoolean("spamPrefixGuard", true);
        boolean quietHours = call.getBoolean("quietHours", false);
        boolean repeatBypass = call.getBoolean("repeatBypass", true);
        boolean autoAnswerBt = call.getBoolean("autoAnswerBt", false);
        boolean autoSpeakerOut = call.getBoolean("autoSpeakerOut", false);
        boolean autoMuteAns = call.getBoolean("autoMuteAnswer", false);
        boolean raiseAnswer = call.getBoolean("raiseToAnswer", false);
        boolean minuteMinder = call.getBoolean("minuteMinder", false);
        boolean voiceFocus = call.getBoolean("voiceFocus", true);
        boolean autoRecord = call.getBoolean("autoRecord", false);
        boolean glassMode = call.getBoolean("glassMode", true);
        int uiMode = call.getInt("uiMode", glassMode ? 0 : 1);
        boolean announceCaller = call.getBoolean("announceCaller", false);
        boolean flashAlert = call.getBoolean("flashAlert", false);
        boolean vibrateConnect = call.getBoolean("vibrateConnect", true);
        String replies = call.getString("quickReplies", "Call you back shortly|Busy right now|In a meeting, will call later|On my way");
        float sky = call.getFloat("sky", 0f);
        int accentIdx = call.getInt("accentIdx", 0);
        boolean haptic = call.getBoolean("haptic", true);
        boolean tone = call.getBoolean("tone", true);

        SharedPreferences sp = getContext().getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
        sp.edit()
            .putString("blocked_csv", blocked != null ? blocked : "")
            .putString("pinned_csv", pinned != null ? pinned : "")
            .putBoolean("flip_silence", flip)
            .putBoolean("block_unknown", blockUnknown)
            .putBoolean("spam_prefix_guard", spamPrefix)
            .putBoolean("quiet_hours", quietHours)
            .putBoolean("repeat_bypass", repeatBypass)
            .putBoolean("auto_answer_bt", autoAnswerBt)
            .putBoolean("auto_speaker_out", autoSpeakerOut)
            .putBoolean("auto_mute_answer", autoMuteAns)
            .putBoolean("raise_to_answer", raiseAnswer)
            .putBoolean("minute_minder", minuteMinder)
            .putBoolean("voice_focus", voiceFocus)
            .putBoolean("auto_record", autoRecord)
            .putBoolean("glass_mode", glassMode)
            .putInt("theme_ui_mode", Math.max(0, Math.min(9, uiMode)))
            .putBoolean("announce_caller", announceCaller)
            .putBoolean("flash_alert", flashAlert)
            .putBoolean("vibrate_connect", vibrateConnect)
            .putString("quick_replies", replies != null ? replies : "")
            .putFloat("theme_sky", sky)
            .putInt("theme_accent_idx", accentIdx)
            .putBoolean("haptic_on", haptic)
            .putBoolean("tone_on", tone)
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
        if (number == null || number.trim().isEmpty()) {
            number = call.getString("phone", "");
        }
        String name = call.getString("name", "");
        int simSlot = call.getInt("simSlot", 1);

        if (number == null || number.trim().isEmpty()) {
            call.reject("Number required");
            return;
        }
        String clean = number.trim();

        // Save pending caller name + SIM so WpInCallActivity shows exact name immediately
        SharedPreferences sp = getContext().getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
        sp.edit()
            .putString("last_dialed_num", clean)
            .putString("last_dialed_name", name != null ? name.trim() : "")
            .putInt("last_dialed_sim", simSlot)
            .putLong("last_dialed_ts", System.currentTimeMillis())
            .apply();

        if (ContextCompat.checkSelfPermission(getContext(), Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(getActivity(), new String[]{
                Manifest.permission.CALL_PHONE,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.READ_PHONE_STATE
            }, 1091);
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
    public void getContacts(PluginCall call) {
        if (ContextCompat.checkSelfPermission(getContext(), Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(getActivity(), new String[]{Manifest.permission.READ_CONTACTS}, 1094);
            JSObject ret = new JSObject();
            ret.put("contacts", new JSArray());
            call.resolve(ret);
            return;
        }
        ioExec.execute(() -> {
            JSArray list = new JSArray();
            Set<String> seen = new HashSet<>();
            Cursor cursor = null;
            try {
                cursor = getContext().getContentResolver().query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    },
                    null, null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
                );
                if (cursor != null) {
                    while (cursor.moveToNext()) {
                        String name = cursor.getString(0);
                        String rawNum = cursor.getString(1);
                        if (rawNum == null) continue;
                        String clean = rawNum.replaceAll("[^\\d+]", "");
                        String digits = clean.replaceAll("\\D", "");
                        String key = digits.length() > 10 ? digits.substring(digits.length() - 10) : digits;
                        if (key.length() < 3 || seen.contains(key)) continue;
                        seen.add(key);

                        JSObject obj = new JSObject();
                        obj.put("name", (name != null && !name.trim().isEmpty()) ? name.trim() : clean);
                        obj.put("number", clean);
                        obj.put("note", "");
                        list.put(obj);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (cursor != null) cursor.close();
            }
            JSObject ret = new JSObject();
            ret.put("contacts", list);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void getCallLog(PluginCall call) {
        fetchCallLogsInternal(call);
    }

    @PluginMethod
    public void getCallLogs(PluginCall call) {
        fetchCallLogsInternal(call);
    }

    private void fetchCallLogsInternal(PluginCall call) {
        int limit = call.getInt("limit", 120);
        if (ContextCompat.checkSelfPermission(getContext(), Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(getActivity(), new String[]{Manifest.permission.READ_CALL_LOG}, 1092);
            JSObject ret = new JSObject();
            ret.put("calls", new JSArray());
            ret.put("logs", new JSArray());
            call.resolve(ret);
            return;
        }
        ioExec.execute(() -> {
            JSArray callsArr = new JSArray();
            Cursor cursor = null;
            try {
                cursor = getContext().getContentResolver().query(
                    CallLog.Calls.CONTENT_URI,
                    new String[]{
                        CallLog.Calls._ID,
                        CallLog.Calls.CACHED_NAME,
                        CallLog.Calls.NUMBER,
                        CallLog.Calls.TYPE,
                        CallLog.Calls.DATE,
                        CallLog.Calls.DURATION
                    },
                    null, null, CallLog.Calls.DATE + " DESC"
                );
                if (cursor != null) {
                    int count = 0;
                    while (cursor.moveToNext() && count < limit) {
                        long id = cursor.getLong(0);
                        String name = cursor.getString(1);
                        String number = cursor.getString(2);
                        int typeCode = cursor.getInt(3);
                        long date = cursor.getLong(4);
                        long duration = cursor.getLong(5);

                        String type = "outgoing";
                        if (typeCode == CallLog.Calls.INCOMING_TYPE) type = "incoming";
                        else if (typeCode == CallLog.Calls.MISSED_TYPE || typeCode == CallLog.Calls.REJECTED_TYPE) type = "missed";

                        JSObject obj = new JSObject();
                        obj.put("id", id);
                        obj.put("name", (name != null && !name.trim().isEmpty()) ? name.trim() : (number != null ? number : ""));
                        obj.put("number", number != null ? number.replaceAll("[^\\d+*#]", "") : "");
                        obj.put("type", type);
                        obj.put("date", date);
                        obj.put("duration", duration);
                        obj.put("time", formatCallDate(date));
                        callsArr.put(obj);
                        count++;
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (cursor != null) cursor.close();
            }
            JSObject ret = new JSObject();
            ret.put("calls", callsArr);
            ret.put("logs", callsArr);
            call.resolve(ret);
        });
    }

    private String formatCallDate(long ts) {
        try {
            Calendar now = Calendar.getInstance();
            Calendar cal = Calendar.getInstance();
            cal.setTimeInMillis(ts);
            SimpleDateFormat tf = new SimpleDateFormat("h:mm a", Locale.US);
            if (now.get(Calendar.YEAR) == cal.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == cal.get(Calendar.DAY_OF_YEAR)) {
                return "Today, " + tf.format(new Date(ts));
            }
            now.add(Calendar.DAY_OF_YEAR, -1);
            if (now.get(Calendar.YEAR) == cal.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == cal.get(Calendar.DAY_OF_YEAR)) {
                return "Yesterday, " + tf.format(new Date(ts));
            }
            SimpleDateFormat df = new SimpleDateFormat("d MMM, h:mm a", Locale.US);
            return df.format(new Date(ts));
        } catch (Exception e) {
            return "";
        }
    }

    @PluginMethod
    public void deleteCallLog(PluginCall call) {
        String id = call.getString("id", "");
        if (id == null || id.trim().isEmpty()) {
            JSObject ret = new JSObject();
            ret.put("deleted", false);
            call.resolve(ret);
            return;
        }
        ioExec.execute(() -> {
            int rows = 0;
            try {
                if (ContextCompat.checkSelfPermission(getContext(), Manifest.permission.WRITE_CALL_LOG) == PackageManager.PERMISSION_GRANTED) {
                    rows = getContext().getContentResolver().delete(
                        CallLog.Calls.CONTENT_URI,
                        CallLog.Calls._ID + "=?",
                        new String[]{id.trim()}
                    );
                }
            } catch (Exception ignored) {}
            JSObject ret = new JSObject();
            ret.put("deleted", rows > 0);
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
