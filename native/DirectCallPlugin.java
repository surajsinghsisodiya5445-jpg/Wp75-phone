package com.suraj.wpphone;

import android.Manifest;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.content.ContentValues;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.provider.MediaStore;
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
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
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
    private MediaPlayer recPlayer = null;
    private String playingRecName = "";
    private static final Object ERR_LOCK = new Object();
    private static final String ERR_PREFS = "wp_error_logs";
    private static final String ERR_KEY = "error_logs_json";
    private static final int ERR_MAX_ITEMS = 40;
    private static volatile boolean crashHandlerInstalled = false;
    private static Thread.UncaughtExceptionHandler prevCrashHandler = null;


    public static void installCrashHandler(Context ctx) {
        if (ctx == null || crashHandlerInstalled) return;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (ERR_LOCK) {
            if (crashHandlerInstalled) return;
            prevCrashHandler = Thread.getDefaultUncaughtExceptionHandler();
            crashHandlerInstalled = true;
            Thread.setDefaultUncaughtExceptionHandler((thread, ex) -> {
                try {
                    String tName = (thread != null && thread.getName() != null) ? thread.getName() : "unknown";
                    logNativeError(appCtx, "CRASH:" + tName, ex, true);
                } catch (Throwable ignored) {}
                if (prevCrashHandler != null) {
                    prevCrashHandler.uncaughtException(thread, ex);
                }
            });
        }
    }

    public static void logNativeError(Context ctx, String tag, Throwable t) {
        logNativeError(ctx, tag, t, false);
    }

    public static void logNativeError(Context ctx, String tag, Throwable t, boolean syncCommit) {
        if (ctx == null || t == null) return;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (ERR_LOCK) {
            try {
                SharedPreferences sp = appCtx.getSharedPreferences(ERR_PREFS, Context.MODE_PRIVATE);
                String raw = sp.getString(ERR_KEY, "[]");
                JSONArray oldArr;
                try {
                    oldArr = new JSONArray((raw != null && !raw.isEmpty()) ? raw : "[]");
                } catch (Exception parseEx) {
                    oldArr = new JSONArray();
                }

                String safeTag = (tag != null && !tag.trim().isEmpty()) ? tag.trim() : "JAVA";
                if (safeTag.length() > 48) safeTag = safeTag.substring(0, 48);

                String rawMsg = t.getClass().getSimpleName() + (t.getMessage() != null && !t.getMessage().isEmpty() ? (": " + t.getMessage()) : "");
                if (rawMsg.length() > 260) rawMsg = rawMsg.substring(0, 260);

                StringBuilder detailSb = new StringBuilder();
                StackTraceElement[] frames = t.getStackTrace();
                if (frames != null) {
                    int appFrames = 0;
                    for (StackTraceElement el : frames) {
                        if (el == null) continue;
                        String cn = el.getClassName() != null ? el.getClassName() : "";
                        if (cn.startsWith("com.suraj.wpphone.")) {
                            if (detailSb.length() > 0) detailSb.append(" | ");
                            detailSb.append(cn.replace("com.suraj.wpphone.", ""))
                                    .append(".").append(el.getMethodName())
                                    .append(":").append(el.getLineNumber());
                            appFrames++;
                            if (appFrames >= 3) break;
                        }
                    }
                    if (appFrames == 0 && frames.length > 0 && frames[0] != null) {
                        detailSb.append(frames[0].getClassName())
                                .append(".").append(frames[0].getMethodName())
                                .append(":").append(frames[0].getLineNumber());
                    }
                }
                String detail = detailSb.toString();
                if (detail.length() > 260) detail = detail.substring(0, 260);

                long now = System.currentTimeMillis();
                if (oldArr.length() > 0) {
                    JSONObject top = oldArr.optJSONObject(0);
                    if (top != null
                        && safeTag.equals(top.optString("tag", ""))
                        && rawMsg.equals(top.optString("msg", ""))
                        && (now - top.optLong("ts", 0L)) < 10_000L) {
                        top.put("count", top.optInt("count", 1) + 1);
                        top.put("ts", now);
                        SharedPreferences.Editor ed = sp.edit().putString(ERR_KEY, oldArr.toString());
                        if (syncCommit) ed.commit(); else ed.apply();
                        return;
                    }
                }

                JSONObject entry = new JSONObject();
                entry.put("ts", now);
                entry.put("source", "JAVA");
                entry.put("tag", safeTag);
                entry.put("msg", rawMsg);
                entry.put("detail", detail);
                entry.put("count", 1);

                JSONArray nextArr = new JSONArray();
                nextArr.put(entry);
                int copyLen = Math.min(oldArr.length(), ERR_MAX_ITEMS - 1);
                for (int i = 0; i < copyLen; i++) {
                    JSONObject item = oldArr.optJSONObject(i);
                    if (item != null) nextArr.put(item);
                }

                SharedPreferences.Editor ed = sp.edit().putString(ERR_KEY, nextArr.toString());
                if (syncCommit) ed.commit(); else ed.apply();
            } catch (Throwable ignored) {}
        }
    }

    @PluginMethod
    public void getErrorLogs(PluginCall call) {
        ioExec.execute(() -> {
            String logsJson = "[]";
            String appVersion = "unknown";
            long versionCode = 0L;
            try {
                SharedPreferences sp = getContext().getSharedPreferences(ERR_PREFS, Context.MODE_PRIVATE);
                logsJson = sp.getString(ERR_KEY, "[]");
                if (logsJson == null || logsJson.trim().isEmpty()) logsJson = "[]";
            } catch (Exception e) {
                logsJson = "[]";
            }
            try {
                PackageInfo pi = getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0);
                if (pi != null) {
                    if (pi.versionName != null) appVersion = pi.versionName;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) versionCode = pi.getLongVersionCode();
                    else versionCode = pi.versionCode;
                }
            } catch (Exception ignored) {}
            String device = Build.MANUFACTURER + " " + Build.MODEL + " | Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")";
            JSObject ret = new JSObject();
            ret.put("logsJson", logsJson);
            ret.put("appVersion", appVersion);
            ret.put("versionCode", versionCode);
            ret.put("deviceInfo", device);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void clearErrorLogs(PluginCall call) {
        synchronized (ERR_LOCK) {
            try {
                SharedPreferences sp = getContext().getSharedPreferences(ERR_PREFS, Context.MODE_PRIVATE);
                sp.edit().remove(ERR_KEY).apply();
            } catch (Exception ignored) {}
        }
        JSObject ret = new JSObject();
        ret.put("cleared", true);
        call.resolve(ret);
    }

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
            logNativeError(getContext(), "requestDefaultDialer", e);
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
        boolean blockForeign = call.getBoolean("blockForeign", false);
        int callLimitMins = call.getInt("callLimitMins", 0);
        boolean maskNumbers = call.getBoolean("maskNumbers", false);
        boolean autoSpeakerOffEar = call.getBoolean("autoSpeakerOffEar", false);
        boolean pocketShield = call.getBoolean("pocketShield", true);
        boolean ringRamp = call.getBoolean("ringRamp", false);
        boolean smartAudioGuard = call.getBoolean("smartAudioGuard", true);
        boolean callSummaryToast = call.getBoolean("callSummaryToast", true);
        boolean safeSwapMute = call.getBoolean("safeSwapMute", false);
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
            .putBoolean("block_foreign", blockForeign)
            .putInt("call_limit_mins", Math.max(0, callLimitMins))
            .putBoolean("mask_numbers", maskNumbers)
            .putBoolean("auto_speaker_off_ear", autoSpeakerOffEar)
            .putBoolean("pocket_shield", pocketShield)
            .putBoolean("ring_ramp", ringRamp)
            .putBoolean("smart_audio_guard", smartAudioGuard)
            .putBoolean("call_summary_toast", callSummaryToast)
            .putBoolean("safe_swap_mute", safeSwapMute)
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
            .putInt("theme_ui_mode", (uiMode == 6) ? 2 : ((uiMode >= 0 && uiMode <= 2) ? uiMode : (glassMode ? 0 : 1)))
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
    public void popLastCallMeta(PluginCall call) {
        SharedPreferences sp = getContext().getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
        String num = sp.getString("last_ended_num", "");
        String name = sp.getString("last_ended_name", "");
        long durSec = sp.getLong("last_ended_dur_sec", -1L);
        boolean wasOut = sp.getBoolean("last_ended_was_out", false);
        long ts = sp.getLong("last_ended_ts", 0L);
        if (ts > 0L) {
            sp.edit()
                .remove("last_ended_num")
                .remove("last_ended_name")
                .remove("last_ended_dur_sec")
                .remove("last_ended_was_out")
                .remove("last_ended_ts")
                .apply();
        }
        JSObject ret = new JSObject();
        ret.put("number", num != null ? num : "");
        ret.put("name", name != null ? name : "");
        ret.put("durationSec", durSec);
        ret.put("wasOutgoing", wasOut);
        ret.put("ts", ts);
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
            } catch (Exception e) {
                logNativeError(getContext(), "getContacts", e);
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
            } catch (Exception e) {
                logNativeError(getContext(), "getCallLog", e);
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
            } catch (Exception e) {
                logNativeError(getContext(), "deleteCallLog", e);
            }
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

    private File getRecordingsDir() {
        File dir = new File(getContext().getExternalFilesDir(Environment.DIRECTORY_MUSIC), "CallRecordings");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private boolean isSafeRecName(String name) {
        if (name == null || name.trim().isEmpty()) return false;
        return !name.contains("/") && !name.contains("\\") && !name.contains("..");
    }

    private void releaseRecPlayer() {
        if (recPlayer != null) {
            try { if (recPlayer.isPlaying()) recPlayer.stop(); } catch (Exception ignored) {}
            try { recPlayer.release(); } catch (Exception ignored) {}
            recPlayer = null;
        }
        playingRecName = "";
    }

    @Override
    protected void handleOnDestroy() {
        releaseRecPlayer();
        ioExec.shutdownNow();
        super.handleOnDestroy();
    }

    @PluginMethod
    public void listRecordings(PluginCall call) {
        ioExec.execute(() -> {
            JSArray arr = new JSArray();
            try {
                File dir = getRecordingsDir();
                File[] files = dir.listFiles();
                if (files != null && files.length > 0) {
                    Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                    for (File f : files) {
                        if (!f.isFile()) continue;
                        JSObject obj = new JSObject();
                        obj.put("name", f.getName());
                        obj.put("sizeBytes", f.length());
                        obj.put("date", f.lastModified());
                        obj.put("time", formatCallDate(f.lastModified()));
                        obj.put("playing", f.getName().equals(playingRecName) && recPlayer != null);
                        arr.put(obj);
                    }
                }
            } catch (Exception e) {
                logNativeError(getContext(), "listRecordings", e);
            }
            JSObject ret = new JSObject();
            ret.put("recordings", arr);
            ret.put("playingName", playingRecName);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void playRecording(PluginCall call) {
        String name = call.getString("name", "");
        if (!isSafeRecName(name)) {
            call.reject("Invalid recording name");
            return;
        }
        File f = new File(getRecordingsDir(), name);
        if (!f.exists() || !f.isFile()) {
            call.reject("Recording not found");
            return;
        }
        try {
            if (name.equals(playingRecName) && recPlayer != null) {
                releaseRecPlayer();
                JSObject ret = new JSObject();
                ret.put("playing", false);
                ret.put("name", "");
                call.resolve(ret);
                return;
            }
            releaseRecPlayer();
            recPlayer = new MediaPlayer();
            recPlayer.setDataSource(f.getAbsolutePath());
            recPlayer.setOnCompletionListener(mp -> releaseRecPlayer());
            recPlayer.prepare();
            recPlayer.start();
            playingRecName = name;
            JSObject ret = new JSObject();
            ret.put("playing", true);
            ret.put("name", name);
            call.resolve(ret);
        } catch (Exception e) {
            logNativeError(getContext(), "playRecording", e);
            releaseRecPlayer();
            call.reject("Could not play recording: " + e.getMessage());
        }
    }

    @PluginMethod
    public void stopRecordingPlayback(PluginCall call) {
        releaseRecPlayer();
        JSObject ret = new JSObject();
        ret.put("stopped", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void deleteRecording(PluginCall call) {
        String name = call.getString("name", "");
        if (!isSafeRecName(name)) {
            call.reject("Invalid recording name");
            return;
        }
        if (name.equals(playingRecName)) releaseRecPlayer();
        boolean deleted = false;
        try {
            File f = new File(getRecordingsDir(), name);
            if (f.exists() && f.isFile()) deleted = f.delete();
        } catch (Exception ignored) {}
        JSObject ret = new JSObject();
        ret.put("deleted", deleted);
        call.resolve(ret);
    }

    @PluginMethod
    public void saveExportFile(PluginCall call) {
        String fileName = call.getString("fileName", "phone-export.csv");
        String content = call.getString("content", "");
        String mimeType = call.getString("mimeType", "text/csv");
        if (!isSafeRecName(fileName)) fileName = "phone-export.csv";
        final String safeName = fileName;
        final String safeMime = (mimeType != null && !mimeType.isEmpty()) ? mimeType : "text/plain";
        final byte[] data = (content != null ? content : "").getBytes(StandardCharsets.UTF_8);

        ioExec.execute(() -> {
            String savedLoc = "";
            boolean ok = false;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    cv.put(MediaStore.Downloads.MIME_TYPE, safeMime);
                    cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri uri = getContext().getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (uri != null) {
                        try (OutputStream os = getContext().getContentResolver().openOutputStream(uri)) {
                            if (os != null) {
                                os.write(data);
                                os.flush();
                                ok = true;
                                savedLoc = "Downloads/" + safeName;
                            }
                        }
                    }
                } else {
                    File dir = getContext().getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
                    if (dir != null && !dir.exists()) dir.mkdirs();
                    File out = new File(dir, safeName);
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        fos.write(data);
                        fos.flush();
                        ok = true;
                        savedLoc = out.getName();
                    }
                }
            } catch (Exception e) {
                logNativeError(getContext(), "saveExportFile", e);
            }
            JSObject ret = new JSObject();
            ret.put("saved", ok);
            ret.put("location", savedLoc);
            call.resolve(ret);
        });
    }
}
