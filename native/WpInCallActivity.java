package com.suraj.wpphone;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.ContactsContract;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class WpInCallActivity extends Activity {

    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ImageView bgPhoto;
    private View scrimView;
    private TextView tvStatus, tvName, tvNumber, tvDtmfDisplay;
    private LinearLayout incomingRow, activeControlsWrap, dtmfWrap;
    private TextView btnMute, btnKeypad, btnSpeaker, btnAddCall, btnHold, btnTorch;

    private boolean isMuted = false;
    private boolean isSpeaker = false;
    private boolean isHeld = false;
    private boolean isTorchOn = false;
    private boolean isKeypadOpen = false;
    private String torchCameraId = null;
    private long callStartMs = 0L;
    private String currentNumber = "";
    private String currentName = "";
    private StringBuilder dtmfBuffer = new StringBuilder();
    private PowerManager.WakeLock proximityLock = null;

    private final Runnable syncLoop = new Runnable() {
        @Override
        public void run() {
            Call call = getCurrentCallSafe();
            if (call != null) {
                bindCall(call);
            }
            mainHandler.postDelayed(this, 650L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        unlockForCallScreen();
        acquireProximityLock();
        setContentView(buildUi());

        Call call = getCurrentCallSafe();
        if (call != null) {
            bindCall(call);
        } else {
            String num = getIntent().getStringExtra("phone");
            String name = getIntent().getStringExtra("name");
            applyIdentity(name, num, "calling...");
            loadContactPhotoAsync(num);
        }
        mainHandler.post(syncLoop);
    }

    @Override
    protected void onDestroy() {
        setTorch(false);
        releaseProximityLock();
        mainHandler.removeCallbacks(syncLoop);
        ioPool.shutdownNow();
        super.onDestroy();
    }

    private void unlockForCallScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        );
    }

    private void acquireProximityLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                proximityLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "wpphone:proximity");
                if (!proximityLock.isHeld()) {
                    proximityLock.acquire(60 * 60 * 1000L);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseProximityLock() {
        try {
            if (proximityLock != null && proximityLock.isHeld()) {
                proximityLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0A101E"));

        bgPhoto = new ImageView(this);
        bgPhoto.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bgPhoto.setVisibility(View.GONE);
        root.addView(bgPhoto, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        scrimView = new View(this);
        applyBackdrop(false);
        root.addView(scrimView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        LinearLayout mainCol = new LinearLayout(this);
        mainCol.setOrientation(LinearLayout.VERTICAL);
        mainCol.setGravity(Gravity.CENTER_HORIZONTAL);
        mainCol.setPadding(dp(22), dp(58), dp(22), dp(36));
        root.addView(mainCol, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        tvStatus = new TextView(this);
        tvStatus.setText("calling mobile...");
        tvStatus.setTextColor(Color.parseColor("#CCFFFFFF"));
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvStatus.setGravity(Gravity.CENTER);
        mainCol.addView(tvStatus);

        tvName = new TextView(this);
        tvName.setTextColor(Color.WHITE);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 42);
        tvName.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tvName.setLetterSpacing(-0.02f);
        tvName.setGravity(Gravity.CENTER);
        tvName.setMaxLines(2);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        nameLp.topMargin = dp(6);
        mainCol.addView(tvName, nameLp);

        tvNumber = new TextView(this);
        tvNumber.setTextColor(Color.parseColor("#B8FFFFFF"));
        tvNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvNumber.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        numLp.topMargin = dp(4);
        mainCol.addView(tvNumber, numLp);

        // Spacer
        mainCol.addView(new View(this), new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        // 1. Incoming Call Row (Red Decline + Green Accept)
        incomingRow = new LinearLayout(this);
        incomingRow.setOrientation(LinearLayout.HORIZONTAL);
        incomingRow.setGravity(Gravity.CENTER);
        incomingRow.setVisibility(View.GONE);

        LinearLayout decWrap = makeCircleAction("✕", "Decline", "#FF3B30", 74, v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.reject(false, null);
            finish();
        });
        LinearLayout.LayoutParams decLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        decLp.rightMargin = dp(86);
        incomingRow.addView(decWrap, decLp);

        LinearLayout accWrap = makeCircleAction("✆", "Accept", "#34C759", 74, v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.answer(0);
        });
        incomingRow.addView(accWrap);
        mainCol.addView(incomingRow);

        // 2. Active Call Controls (2x3 Glass Grid + Red End Button)
        activeControlsWrap = new LinearLayout(this);
        activeControlsWrap.setOrientation(LinearLayout.VERTICAL);
        activeControlsWrap.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout gridRow1 = new LinearLayout(this);
        gridRow1.setOrientation(LinearLayout.HORIZONTAL);
        gridRow1.setGravity(Gravity.CENTER);

        btnMute = makeGlassCircle("🎙", 72);
        btnKeypad = makeGlassCircle("▦", 72);
        btnSpeaker = makeGlassCircle("🔊", 72);

        gridRow1.addView(wrapWithLabel(btnMute, "Mute", 24));
        gridRow1.addView(wrapWithLabel(btnKeypad, "Keypad", 24));
        gridRow1.addView(wrapWithLabel(btnSpeaker, "Speaker", 0));
        activeControlsWrap.addView(gridRow1);

        LinearLayout gridRow2 = new LinearLayout(this);
        gridRow2.setOrientation(LinearLayout.HORIZONTAL);
        gridRow2.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        r2Lp.topMargin = dp(18);
        gridRow2.setLayoutParams(r2Lp);

        btnAddCall = makeGlassCircle("＋", 72);
        btnHold = makeGlassCircle("⏸", 72);
        btnTorch = makeGlassCircle("☀", 72);

        gridRow2.addView(wrapWithLabel(btnAddCall, "Add", 24));
        gridRow2.addView(wrapWithLabel(btnHold, "Hold", 24));
        gridRow2.addView(wrapWithLabel(btnTorch, "Torch", 0));
        activeControlsWrap.addView(gridRow2);

        // 3. In-Call Working DTMF Keypad (Hidden by default)
        dtmfWrap = new LinearLayout(this);
        dtmfWrap.setOrientation(LinearLayout.VERTICAL);
        dtmfWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        dtmfWrap.setVisibility(View.GONE);

        tvDtmfDisplay = new TextView(this);
        tvDtmfDisplay.setTextColor(Color.WHITE);
        tvDtmfDisplay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        tvDtmfDisplay.setGravity(Gravity.CENTER);
        tvDtmfDisplay.setSingleLine(true);
        LinearLayout.LayoutParams dtmfDispLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(36)
        );
        dtmfDispLp.bottomMargin = dp(8);
        dtmfWrap.addView(tvDtmfDisplay, dtmfDispLp);

        String[][] keys = {
            {"1", "2", "3"},
            {"4", "5", "6"},
            {"7", "8", "9"},
            {"*", "0", "#"}
        };
        for (String[] rowKeys : keys) {
            LinearLayout kRow = new LinearLayout(this);
            kRow.setOrientation(LinearLayout.HORIZONTAL);
            kRow.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams krLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            krLp.bottomMargin = dp(10);
            kRow.setLayoutParams(krLp);
            for (int j = 0; j < rowKeys.length; j++) {
                final char digit = rowKeys[j].charAt(0);
                TextView kBtn = makeGlassCircle(rowKeys[j], 64);
                kBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
                kBtn.setOnClickListener(v -> sendDtmf(digit));
                LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(dp(64), dp(64));
                if (j < 2) kLp.rightMargin = dp(18);
                kRow.addView(kBtn, kLp);
            }
            dtmfWrap.addView(kRow);
        }

        TextView btnHideKeypad = new TextView(this);
        btnHideKeypad.setText("Hide Keypad");
        btnHideKeypad.setTextColor(Color.WHITE);
        btnHideKeypad.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btnHideKeypad.setPadding(dp(16), dp(8), dp(16), dp(8));
        btnHideKeypad.setOnClickListener(v -> toggleKeypad(false));
        dtmfWrap.addView(btnHideKeypad);

        mainCol.addView(dtmfWrap);
        mainCol.addView(activeControlsWrap);

        // Bottom Red End Call Circle (Shared for Active & DTMF mode)
        LinearLayout endWrap = makeCircleAction("✕", "", "#FF3B30", 74, v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.disconnect();
            finish();
        });
        endWrap.setId(View.generateViewId());
        LinearLayout.LayoutParams endLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        endLp.topMargin = dp(26);
        activeControlsWrap.addView(endWrap, endLp);

        wireActions();
        return root;
    }

    private void wireActions() {
        btnMute.setOnClickListener(v -> {
            isMuted = !isMuted;
            boolean ok = invokeServiceVoid("setMuted", new Class<?>[]{boolean.class}, new Object[]{isMuted});
            if (!ok) {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) am.setMicrophoneMute(isMuted);
            }
            styleCircleToggle(btnMute, isMuted);
        });

        btnSpeaker.setOnClickListener(v -> {
            isSpeaker = !isSpeaker;
            int route = isSpeaker ? CallAudioState.ROUTE_SPEAKER : CallAudioState.ROUTE_EARPIECE;
            boolean ok = invokeServiceVoid("setAudioRoute", new Class<?>[]{int.class}, new Object[]{route});
            if (!ok) {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) am.setSpeakerphoneOn(isSpeaker);
            }
            styleCircleToggle(btnSpeaker, isSpeaker);
        });

        btnHold.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c == null) return;
            isHeld = !isHeld;
            if (isHeld) c.hold(); else c.unhold();
            styleCircleToggle(btnHold, isHeld);
        });

        btnKeypad.setOnClickListener(v -> toggleKeypad(true));

        btnAddCall.setOnClickListener(v -> {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        });

        btnTorch.setOnClickListener(v -> {
            isTorchOn = !isTorchOn;
            setTorch(isTorchOn);
            styleCircleToggle(btnTorch, isTorchOn);
        });
    }

    private void toggleKeypad(boolean show) {
        isKeypadOpen = show;
        dtmfWrap.setVisibility(show ? View.VISIBLE : View.GONE);
        activeControlsWrap.setVisibility(show ? View.GONE : View.VISIBLE);
    }

    private void sendDtmf(char digit) {
        dtmfBuffer.append(digit);
        tvDtmfDisplay.setText(dtmfBuffer.toString());
        Call c = getCurrentCallSafe();
        if (c != null) {
            try {
                c.playDtmfTone(digit);
                mainHandler.postDelayed(() -> {
                    try { c.stopDtmfTone(); } catch (Exception ignored) {}
                }, 160L);
            } catch (Exception ignored) {
            }
        }
    }

    private Call getCurrentCallSafe() {
        try {
            Class<?> svcClass = Class.forName("com.suraj.wpphone.WpInCallService");
            Field f = svcClass.getDeclaredField("currentCall");
            f.setAccessible(true);
            Object val = f.get(null);
            if (val instanceof Call) return (Call) val;
        } catch (Exception ignored) {
        }
        return null;
    }

    private boolean invokeServiceVoid(String methodName, Class<?>[] types, Object[] args) {
        try {
            Class<?> svcClass = Class.forName("com.suraj.wpphone.WpInCallService");
            Field f = svcClass.getDeclaredField("instance");
            f.setAccessible(true);
            Object svc = f.get(null);
            if (svc instanceof InCallService) {
                Method m = InCallService.class.getDeclaredMethod(methodName, types);
                m.setAccessible(true);
                m.invoke(svc, args);
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void bindCall(Call call) {
        String num = call.getDetails() != null && call.getDetails().getHandle() != null
            ? call.getDetails().getHandle().getSchemeSpecificPart()
            : currentNumber;
        String caller = call.getDetails() != null ? call.getDetails().getCallerDisplayName() : null;
        int state = call.getState();

        if (state == Call.STATE_RINGING) {
            incomingRow.setVisibility(View.VISIBLE);
            activeControlsWrap.setVisibility(View.GONE);
            dtmfWrap.setVisibility(View.GONE);
            applyIdentity(caller, num, "Incoming Call");
        } else if (state == Call.STATE_ACTIVE) {
            incomingRow.setVisibility(View.GONE);
            if (!isKeypadOpen) activeControlsWrap.setVisibility(View.VISIBLE);
            if (callStartMs == 0L) callStartMs = System.currentTimeMillis();
            long sec = Math.max(0L, (System.currentTimeMillis() - callStartMs) / 1000L);
            applyIdentity(caller, num, String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L));
        } else if (state == Call.STATE_DISCONNECTED) {
            finish();
            return;
        } else {
            incomingRow.setVisibility(View.GONE);
            if (!isKeypadOpen) activeControlsWrap.setVisibility(View.VISIBLE);
            applyIdentity(caller, num, state == Call.STATE_HOLDING ? "On Hold" : "calling mobile...");
        }
        if (num != null && !num.equals(currentNumber)) {
            loadContactPhotoAsync(num);
        }
    }

    private void applyIdentity(String name, String number, String status) {
        currentNumber = number != null ? number : "";
        String display = (name != null && !name.trim().isEmpty())
            ? name.trim()
            : (!currentNumber.isEmpty() ? currentNumber : "Unknown");
        currentName = display;
        tvName.setText(display);
        tvNumber.setText(currentNumber.equals(display) ? "" : currentNumber);
        tvStatus.setText(status);
    }

    private void loadContactPhotoAsync(String phone) {
        if (phone == null || phone.trim().isEmpty()) {
            setPhotoBackdrop(null);
            return;
        }
        ioPool.execute(() -> {
            Bitmap bmp = null;
            try {
                Uri uri = Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phone)
                );
                try (Cursor c = getContentResolver().query(
                    uri,
                    new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.PHOTO_URI},
                    null, null, null
                )) {
                    if (c != null && c.moveToFirst()) {
                        String foundName = c.getString(0);
                        String photoUri = c.getString(1);
                        if (foundName != null && !foundName.trim().isEmpty()) {
                            mainHandler.post(() -> {
                                currentName = foundName.trim();
                                tvName.setText(currentName);
                                tvNumber.setText(currentNumber);
                            });
                        }
                        if (photoUri != null) {
                            try (InputStream is = getContentResolver().openInputStream(Uri.parse(photoUri))) {
                                bmp = BitmapFactory.decodeStream(is);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            Bitmap finalBmp = bmp;
            mainHandler.post(() -> setPhotoBackdrop(finalBmp));
        });
    }

    private void setPhotoBackdrop(Bitmap bmp) {
        if (bmp != null && bmp.getWidth() >= 120 && bmp.getHeight() >= 120) {
            bgPhoto.setImageBitmap(bmp);
            bgPhoto.setVisibility(View.VISIBLE);
            applyBackdrop(true);
        } else {
            bgPhoto.setImageDrawable(null);
            bgPhoto.setVisibility(View.GONE);
            applyBackdrop(false);
        }
    }

    private void applyBackdrop(boolean hasPhoto) {
        GradientDrawable grad = hasPhoto
            ? new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#A60A101E"), Color.parseColor("#330A101E"), Color.parseColor("#CC0A101E")}
            )
            : new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#1D3557"), Color.parseColor("#0F172A"), Color.parseColor("#1E1B4B")}
            );
        scrimView.setBackground(grad);
    }

    private void setTorch(boolean enable) {
        try {
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            if (cm == null) return;
            if (torchCameraId == null) {
                for (String id : cm.getCameraIdList()) {
                    torchCameraId = id;
                    break;
                }
            }
            if (torchCameraId != null) {
                cm.setTorchMode(torchCameraId, enable);
            }
        } catch (Exception ignored) {
        }
    }

    private LinearLayout makeCircleAction(String icon, String label, String fillHex, int sizeDp, View.OnClickListener click) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView btn = new TextView(this);
        btn.setText(icon);
        btn.setTextColor(Color.WHITE);
        btn.setGravity(Gravity.CENTER);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        btn.setBackground(circleDrawable(fillHex, "#44FFFFFF"));
        btn.setOnClickListener(click);
        wrap.addView(btn, new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));

        if (label != null && !label.isEmpty()) {
            TextView lbl = new TextView(this);
            lbl.setText(label);
            lbl.setTextColor(Color.WHITE);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            lbl.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lLp.topMargin = dp(8);
            wrap.addView(lbl, lLp);
        }
        return wrap;
    }

    private TextView makeGlassCircle(String icon, int sizeDp) {
        TextView btn = new TextView(this);
        btn.setText(icon);
        btn.setTextColor(Color.WHITE);
        btn.setGravity(Gravity.CENTER);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        btn.setBackground(circleDrawable("#33FFFFFF", "#4DFFFFFF"));
        btn.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return btn;
    }

    private LinearLayout wrapWithLabel(TextView btn, String label, int rightMarginDp) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        if (rightMarginDp > 0) wLp.rightMargin = dp(rightMarginDp);
        wrap.setLayoutParams(wLp);

        wrap.addView(btn);

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(Color.parseColor("#E6FFFFFF"));
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        lbl.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lLp.topMargin = dp(6);
        wrap.addView(lbl, lLp);
        return wrap;
    }

    private void styleCircleToggle(TextView btn, boolean active) {
        btn.setBackground(circleDrawable(active ? "#FFFFFFFF" : "#33FFFFFF", active ? "#FFFFFFFF" : "#4DFFFFFF"));
        btn.setTextColor(active ? Color.parseColor("#0F172A") : Color.WHITE);
    }

    private GradientDrawable circleDrawable(String fillHex, String strokeHex) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(Color.parseColor(fillHex));
        d.setStroke(dp(1), Color.parseColor(strokeHex));
        return d;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
