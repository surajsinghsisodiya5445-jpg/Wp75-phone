package com.suraj.wpphone;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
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
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Calendar;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class WpInCallActivity extends Activity {

    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // Dynamic Theme Palette (Day / Shaam / Night — matches index-tactile-ultra.html)
    private int colBgTop, colBgBot, colCard, colCardElev, colText, colMuted, colShadowDark, colRimLight, colAccent;

    private TextView tvStatus, tvName, tvNumber, tvDtmfDisplay;
    private LinearLayout incomingRow, activeBoxWrap, dtmfBoxWrap, endBtnWrap;
    private TactileIconBtn btnMute, btnKeypad, btnSpeaker, btnAddCall, btnHold, btnTorch;

    private boolean isMuted = false;
    private boolean isSpeaker = false;
    private boolean isHeld = false;
    private boolean isTorchOn = false;
    private boolean isKeypadOpen = false;
    private String torchCameraId = null;
    private long callStartMs = 0L;
    private String currentNumber = "";
    private String currentName = "";
    private final StringBuilder dtmfBuffer = new StringBuilder();
    private PowerManager.WakeLock proximityLock = null;

    private final Runnable syncLoop = new Runnable() {
        @Override
        public void run() {
            Call call = getCurrentCallSafe();
            if (call != null) {
                bindCall(call);
            }
            mainHandler.postDelayed(this, 600L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        unlockForCallScreen();
        acquireProximityLock();
        resolveNeoPalette();
        setContentView(buildUi());

        Call call = getCurrentCallSafe();
        if (call != null) {
            bindCall(call);
        } else {
            String num = getIntent().getStringExtra("phone");
            String name = getIntent().getStringExtra("name");
            applyIdentity(name, num, "calling...");
            lookupContactNameAsync(num);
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

    private void resolveNeoPalette() {
        int nightMask = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        boolean isNight = (nightMask == Configuration.UI_MODE_NIGHT_YES) || (hour >= 20 || hour < 6);
        boolean isShaam = !isNight && (hour >= 16 && hour < 20);

        colAccent = Color.parseColor("#007AFF");
        if (isNight) {
            colBgTop = Color.parseColor("#131826");
            colBgBot = Color.parseColor("#0B0E16");
            colCard = Color.parseColor("#171C28");
            colCardElev = Color.parseColor("#212838");
            colText = Color.parseColor("#F8FAFC");
            colMuted = Color.parseColor("#94A3B8");
            colShadowDark = Color.parseColor("#B0000000");
            colRimLight = Color.parseColor("#22FFFFFF");
        } else if (isShaam) {
            colBgTop = Color.parseColor("#F4DFD0");
            colBgBot = Color.parseColor("#E8CFC0");
            colCard = Color.parseColor("#F7E6DA");
            colCardElev = Color.parseColor("#FFF2E8");
            colText = Color.parseColor("#2E1A16");
            colMuted = Color.parseColor("#7A564A");
            colShadowDark = Color.parseColor("#6E9C6852");
            colRimLight = Color.parseColor("#E6FFF6EE");
        } else {
            colBgTop = Color.parseColor("#F3F7FC");
            colBgBot = Color.parseColor("#E4ECF6");
            colCard = Color.parseColor("#F1F5FA");
            colCardElev = Color.parseColor("#FFFFFF");
            colText = Color.parseColor("#0F172A");
            colMuted = Color.parseColor("#64748B");
            colShadowDark = Color.parseColor("#758496B2");
            colRimLight = Color.parseColor("#F5FFFFFF");
        }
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
        GradientDrawable bgGrad = new GradientDrawable(
            GradientDrawable.Orientation.TR_BL,
            new int[]{colBgTop, colBgBot}
        );
        root.setBackground(bgGrad);

        LinearLayout mainCol = new LinearLayout(this);
        mainCol.setOrientation(LinearLayout.VERTICAL);
        mainCol.setGravity(Gravity.CENTER_HORIZONTAL);
        mainCol.setPadding(dp(22), dp(72), dp(22), dp(42));
        root.addView(mainCol, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        // Subtle Status / Timer
        tvStatus = new TextView(this);
        tvStatus.setText("calling...");
        tvStatus.setTextColor(colMuted);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tvStatus.setLetterSpacing(0.04f);
        tvStatus.setGravity(Gravity.CENTER);
        mainCol.addView(tvStatus);

        // GIANT Embossed Caller Name with Directional Shadow Depth
        tvName = new TextView(this);
        tvName.setTextColor(colText);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 48);
        tvName.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tvName.setLetterSpacing(-0.03f);
        tvName.setGravity(Gravity.CENTER);
        tvName.setMaxLines(2);
        tvName.setShadowLayer(dp(12), -dp(4), dp(6), colShadowDark);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        nameLp.topMargin = dp(8);
        mainCol.addView(tvName, nameLp);

        // Small Minimal Number Below Name
        tvNumber = new TextView(this);
        tvNumber.setTextColor(colMuted);
        tvNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvNumber.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        numLp.topMargin = dp(6);
        mainCol.addView(tvNumber, numLp);

        // Flexible Spacer
        mainCol.addView(new View(this), new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        // 1. INCOMING CALL: Minimalist Glossy Red Drop (Decline) & Green Drop (Answer) — NO TEXT!
        incomingRow = new LinearLayout(this);
        incomingRow.setOrientation(LinearLayout.HORIZONTAL);
        incomingRow.setGravity(Gravity.CENTER);
        incomingRow.setVisibility(View.GONE);
        incomingRow.setClipChildren(false);
        incomingRow.setClipToPadding(false);

        GelDropButton btnDecline = new GelDropButton(this, false);
        btnDecline.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.reject(false, null);
            finish();
        });
        LinearLayout.LayoutParams decLp = new LinearLayout.LayoutParams(dp(128), dp(82));
        decLp.rightMargin = dp(24);
        incomingRow.addView(btnDecline, decLp);

        GelDropButton btnAnswer = new GelDropButton(this, true);
        btnAnswer.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.answer(0);
        });
        incomingRow.addView(btnAnswer, new LinearLayout.LayoutParams(dp(128), dp(82)));
        mainCol.addView(incomingRow);

        // 2. ACTIVE CALL: Elevated Neo-Tactile Box with 6 Clean Vector Icons (NO Emojis!)
        activeBoxWrap = new NeoTactileBox(this);
        activeBoxWrap.setOrientation(LinearLayout.VERTICAL);
        activeBoxWrap.setGravity(Gravity.CENTER);
        activeBoxWrap.setPadding(dp(20), dp(22), dp(20), dp(22));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER);

        btnMute = new TactileIconBtn(this, TactileIconBtn.ICON_MUTE);
        btnKeypad = new TactileIconBtn(this, TactileIconBtn.ICON_KEYPAD);
        btnSpeaker = new TactileIconBtn(this, TactileIconBtn.ICON_SPEAKER);

        row1.addView(btnMute, makeGridBtnLp(18));
        row1.addView(btnKeypad, makeGridBtnLp(18));
        row1.addView(btnSpeaker, makeGridBtnLp(0));
        activeBoxWrap.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        r2Lp.topMargin = dp(16);
        row2.setLayoutParams(r2Lp);

        btnAddCall = new TactileIconBtn(this, TactileIconBtn.ICON_ADD);
        btnHold = new TactileIconBtn(this, TactileIconBtn.ICON_HOLD);
        btnTorch = new TactileIconBtn(this, TactileIconBtn.ICON_TORCH);

        row2.addView(btnAddCall, makeGridBtnLp(18));
        row2.addView(btnHold, makeGridBtnLp(18));
        row2.addView(btnTorch, makeGridBtnLp(0));
        activeBoxWrap.addView(row2);

        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        boxLp.leftMargin = dp(6);
        boxLp.rightMargin = dp(6);
        mainCol.addView(activeBoxWrap, boxLp);

        // 3. DTMF KEYPAD: Same Elevated Neo-Tactile Box
        dtmfBoxWrap = new NeoTactileBox(this);
        dtmfBoxWrap.setOrientation(LinearLayout.VERTICAL);
        dtmfBoxWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        dtmfBoxWrap.setPadding(dp(18), dp(16), dp(18), dp(14));
        dtmfBoxWrap.setVisibility(View.GONE);

        tvDtmfDisplay = new TextView(this);
        tvDtmfDisplay.setTextColor(colText);
        tvDtmfDisplay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        tvDtmfDisplay.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvDtmfDisplay.setGravity(Gravity.CENTER);
        tvDtmfDisplay.setSingleLine(true);
        LinearLayout.LayoutParams ddLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(34)
        );
        ddLp.bottomMargin = dp(8);
        dtmfBoxWrap.addView(tvDtmfDisplay, ddLp);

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
                TactileDigitBtn kBtn = new TactileDigitBtn(this, rowKeys[j]);
                kBtn.setOnClickListener(v -> sendDtmf(digit));
                LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(dp(64), dp(54));
                if (j < 2) kLp.rightMargin = dp(14);
                kRow.addView(kBtn, kLp);
            }
            dtmfBoxWrap.addView(kRow);
        }

        TextView btnHide = new TextView(this);
        btnHide.setText("Hide Keypad");
        btnHide.setTextColor(colAccent);
        btnHide.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btnHide.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btnHide.setPadding(dp(16), dp(6), dp(16), dp(4));
        btnHide.setOnClickListener(v -> toggleKeypad(false));
        dtmfBoxWrap.addView(btnHide);
        mainCol.addView(dtmfBoxWrap, boxLp);

        // 4. ACTIVE END CALL: Glossy 3D Red Drop Button (NO TEXT!)
        endBtnWrap = new LinearLayout(this);
        endBtnWrap.setGravity(Gravity.CENTER);
        endBtnWrap.setClipChildren(false);
        endBtnWrap.setClipToPadding(false);
        LinearLayout.LayoutParams endWrapLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        endWrapLp.topMargin = dp(24);

        GelDropButton btnEnd = new GelDropButton(this, false);
        btnEnd.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.disconnect();
            finish();
        });
        endBtnWrap.addView(btnEnd, new LinearLayout.LayoutParams(dp(156), dp(78)));
        mainCol.addView(endBtnWrap, endWrapLp);

        wireActions();
        return root;
    }

    private LinearLayout.LayoutParams makeGridBtnLp(int rightMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(72), dp(72));
        if (rightMarginDp > 0) lp.rightMargin = dp(rightMarginDp);
        return lp;
    }

    private void wireActions() {
        btnMute.setOnClickListener(v -> {
            isMuted = !isMuted;
            boolean ok = invokeServiceVoid("setMuted", new Class<?>[]{boolean.class}, new Object[]{isMuted});
            if (!ok) {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) am.setMicrophoneMute(isMuted);
            }
            btnMute.setActive(isMuted);
        });

        btnSpeaker.setOnClickListener(v -> {
            isSpeaker = !isSpeaker;
            int route = isSpeaker ? CallAudioState.ROUTE_SPEAKER : CallAudioState.ROUTE_EARPIECE;
            boolean ok = invokeServiceVoid("setAudioRoute", new Class<?>[]{int.class}, new Object[]{route});
            if (!ok) {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) am.setSpeakerphoneOn(isSpeaker);
            }
            btnSpeaker.setActive(isSpeaker);
        });

        btnHold.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c == null) return;
            isHeld = !isHeld;
            if (isHeld) c.hold(); else c.unhold();
            btnHold.setActive(isHeld);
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
            btnTorch.setActive(isTorchOn);
        });
    }

    private void toggleKeypad(boolean show) {
        isKeypadOpen = show;
        dtmfBoxWrap.setVisibility(show ? View.VISIBLE : View.GONE);
        activeBoxWrap.setVisibility(show ? View.GONE : View.VISIBLE);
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
            activeBoxWrap.setVisibility(View.GONE);
            dtmfBoxWrap.setVisibility(View.GONE);
            endBtnWrap.setVisibility(View.GONE);
            applyIdentity(caller, num, "incoming call");
        } else if (state == Call.STATE_ACTIVE) {
            incomingRow.setVisibility(View.GONE);
            endBtnWrap.setVisibility(View.VISIBLE);
            if (!isKeypadOpen) activeBoxWrap.setVisibility(View.VISIBLE);
            if (callStartMs == 0L) callStartMs = System.currentTimeMillis();
            long sec = Math.max(0L, (System.currentTimeMillis() - callStartMs) / 1000L);
            applyIdentity(caller, num, String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L));
        } else if (state == Call.STATE_DISCONNECTED) {
            finish();
            return;
        } else {
            incomingRow.setVisibility(View.GONE);
            endBtnWrap.setVisibility(View.VISIBLE);
            if (!isKeypadOpen) activeBoxWrap.setVisibility(View.VISIBLE);
            applyIdentity(caller, num, state == Call.STATE_HOLDING ? "on hold" : "calling...");
        }
        if (num != null && !num.equals(currentNumber)) {
            lookupContactNameAsync(num);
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

    private void lookupContactNameAsync(String phone) {
        if (phone == null || phone.trim().isEmpty()) return;
        ioPool.execute(() -> {
            try {
                Uri uri = Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phone)
                );
                try (Cursor c = getContentResolver().query(
                    uri, new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null
                )) {
                    if (c != null && c.moveToFirst()) {
                        String foundName = c.getString(0);
                        if (foundName != null && !foundName.trim().isEmpty()) {
                            mainHandler.post(() -> {
                                currentName = foundName.trim();
                                tvName.setText(currentName);
                                tvNumber.setText(currentNumber);
                            });
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        });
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

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ===== 1. ELEVATED NEO-TACTILE BOX (Matches Photo 2 Floating Card & App UI) =====
    private class NeoTactileBox extends LinearLayout {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        NeoTactileBox(Context ctx) {
            super(ctx);
            setWillNotDraw(false);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        @Override
        protected void onDraw(Canvas c) {
            float pad = dp(12);
            rect.set(pad, pad, getWidth() - pad, getHeight() - pad);
            float r = dp(30);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(colCard);
            paint.setShadowLayer(dp(18), -dp(7), dp(11), colShadowDark);
            c.drawRoundRect(rect, r, r, paint);

            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(dp(1.5f));
            rimPaint.setColor(colRimLight);
            c.drawRoundRect(rect, r, r, rimPaint);
            super.onDraw(c);
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }
    }

    // ===== 2. 3D GLOSSY GEL WATER-DROP BUTTON (Green Answer / Red End — Photo 2 Style) =====
    private class GelDropButton extends View {
        private final boolean isGreen;
        private boolean pressed = false;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF glossRect = new RectF();

        GelDropButton(Context ctx, boolean isGreen) {
            super(ctx);
            this.isGreen = isGreen;
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            setClickable(true);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                pressed = true;
                animate().scaleX(0.93f).scaleY(0.93f).setDuration(90).start();
                invalidate();
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                pressed = false;
                animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                invalidate();
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float padX = dp(10);
            float padY = dp(10);
            rect.set(padX, padY, w - padX, h - padY);
            float r = rect.height() / 2.2f;

            // Deep glossy colored ambient shadow
            int cTop = isGreen ? Color.parseColor("#0B8F41") : Color.parseColor("#C91A16");
            int cMid = isGreen ? Color.parseColor("#18C95E") : Color.parseColor("#F5382E");
            int cBot = isGreen ? Color.parseColor("#38F080") : Color.parseColor("#FF6B63");
            int shadowCol = isGreen ? Color.parseColor("#7512B852") : Color.parseColor("#75E62820");

            fillPaint.setShader(new LinearGradient(rect.left, rect.top, rect.left, rect.bottom,
                new int[]{cTop, cMid, cBot}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            fillPaint.setShadowLayer(pressed ? dp(8) : dp(16), -dp(4), pressed ? dp(4) : dp(10), shadowCol);
            c.drawRoundRect(rect, r, r, fillPaint);

            // Top specular glass highlight
            glossRect.set(rect.left + dp(6), rect.top + dp(3), rect.right - dp(6), rect.top + rect.height() * 0.46f);
            glossPaint.setShader(new LinearGradient(0, glossRect.top, 0, glossRect.bottom,
                Color.parseColor("#88FFFFFF"), Color.parseColor("#00FFFFFF"), Shader.TileMode.CLAMP));
            c.drawRoundRect(glossRect, r * 0.7f, r * 0.7f, glossPaint);

            // Crisp translucent inner rim
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(dp(1.5f));
            rimPaint.setColor(Color.parseColor("#99FFFFFF"));
            c.drawRoundRect(rect, r, r, rimPaint);

            // Clean minimalist vector phone handset icon (no text!)
            drawHandsetIcon(c, w / 2f, h / 2f, dp(15), !isGreen);
        }

        private void drawHandsetIcon(Canvas c, float cx, float cy, float s, boolean hangup) {
            c.save();
            c.translate(cx, cy);
            if (hangup) {
                c.rotate(135f);
            } else {
                c.rotate(-12f);
            }
            iconPaint.setStyle(Paint.Style.FILL);
            iconPaint.setColor(Color.WHITE);
            iconPaint.setShadowLayer(dp(4), 0, dp(2), Color.parseColor("#44000000"));

            Path p = new Path();
            p.moveTo(-s * 0.78f, -s * 0.25f);
            p.cubicTo(-s * 0.85f, -s * 0.75f, -s * 0.35f, -s * 0.85f, -s * 0.18f, -s * 0.48f);
            p.lineTo(-s * 0.08f, -s * 0.20f);
            p.cubicTo(-s * 0.02f, -s * 0.05f, -s * 0.22f, s * 0.05f, -s * 0.12f, s * 0.18f);
            p.cubicTo(s * 0.02f, s * 0.32f, s * 0.12f, s * 0.12f, s * 0.28f, s * 0.18f);
            p.lineTo(s * 0.56f, s * 0.28f);
            p.cubicTo(s * 0.92f, s * 0.45f, s * 0.82f, s * 0.95f, s * 0.32f, s * 0.88f);
            p.cubicTo(-s * 0.35f, s * 0.78f, -s * 0.70f, s * 0.42f, -s * 0.78f, -s * 0.25f);
            p.close();
            c.drawPath(p, iconPaint);
            c.restore();
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }
    }

    // ===== 3. CLEAN VECTOR NEO-TACTILE ICON BUTTON (Zero Emojis!) =====
    private class TactileIconBtn extends View {
        static final int ICON_MUTE = 1;
        static final int ICON_KEYPAD = 2;
        static final int ICON_SPEAKER = 3;
        static final int ICON_ADD = 4;
        static final int ICON_HOLD = 5;
        static final int ICON_TORCH = 6;

        private final int iconType;
        private boolean active = false;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint icoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();

        TactileIconBtn(Context ctx, int iconType) {
            super(ctx);
            this.iconType = iconType;
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            setClickable(true);
        }

        void setActive(boolean a) {
            this.active = a;
            invalidate();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                animate().scaleX(0.90f).scaleY(0.90f).setDuration(80).start();
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                animate().scaleX(1f).scaleY(1f).setDuration(130).start();
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float rad = Math.min(cx, cy) - dp(6);

            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setColor(active ? colAccent : colCardElev);
            bgPaint.setShadowLayer(dp(10), -dp(4), dp(6), active ? Color.parseColor("#66007AFF") : colShadowDark);
            c.drawCircle(cx, cy, rad, bgPaint);

            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(dp(1.2f));
            rimPaint.setColor(active ? Color.parseColor("#66FFFFFF") : colRimLight);
            c.drawCircle(cx, cy, rad, rimPaint);

            icoPaint.setColor(active ? Color.WHITE : colText);
            icoPaint.setStyle(Paint.Style.STROKE);
            icoPaint.setStrokeWidth(dp(2.2f));
            icoPaint.setStrokeCap(Paint.Cap.ROUND);
            icoPaint.setStrokeJoin(Paint.Join.ROUND);

            float s = dp(11);
            if (iconType == ICON_MUTE) {
                oval.set(cx - s * 0.38f, cy - s * 0.95f, cx + s * 0.38f, cy + s * 0.15f);
                c.drawRoundRect(oval, s * 0.38f, s * 0.38f, icoPaint);
                oval.set(cx - s * 0.72f, cy - s * 0.35f, cx + s * 0.72f, cy + s * 0.55f);
                c.drawArc(oval, 0, 180, false, icoPaint);
                c.drawLine(cx, cy + s * 0.55f, cx, cy + s * 0.95f, icoPaint);
                if (active) {
                    c.drawLine(cx - s * 0.85f, cy - s * 0.85f, cx + s * 0.85f, cy + s * 0.85f, icoPaint);
                }
            } else if (iconType == ICON_KEYPAD) {
                icoPaint.setStyle(Paint.Style.FILL);
                float g = s * 0.62f;
                for (int r = -1; r <= 1; r++) {
                    for (int col = -1; col <= 1; col++) {
                        c.drawCircle(cx + col * g, cy + r * g, dp(2.2f), icoPaint);
                    }
                }
            } else if (iconType == ICON_SPEAKER) {
                Path p = new Path();
                p.moveTo(cx - s * 0.85f, cy - s * 0.32f);
                p.lineTo(cx - s * 0.42f, cy - s * 0.32f);
                p.lineTo(cx + s * 0.10f, cy - s * 0.78f);
                p.lineTo(cx + s * 0.10f, cy + s * 0.78f);
                p.lineTo(cx - s * 0.42f, cy + s * 0.32f);
                p.lineTo(cx - s * 0.85f, cy + s * 0.32f);
                p.close();
                c.drawPath(p, icoPaint);
                oval.set(cx + s * 0.15f, cy - s * 0.45f, cx + s * 0.65f, cy + s * 0.45f);
                c.drawArc(oval, -50, 100, false, icoPaint);
                oval.set(cx + s * 0.30f, cy - s * 0.78f, cx + s * 0.95f, cy + s * 0.78f);
                c.drawArc(oval, -50, 100, false, icoPaint);
            } else if (iconType == ICON_ADD) {
                c.drawLine(cx - s * 0.75f, cy, cx + s * 0.75f, cy, icoPaint);
                c.drawLine(cx, cy - s * 0.75f, cx, cy + s * 0.75f, icoPaint);
            } else if (iconType == ICON_HOLD) {
                c.drawLine(cx - s * 0.38f, cy - s * 0.72f, cx - s * 0.38f, cy + s * 0.72f, icoPaint);
                c.drawLine(cx + s * 0.38f, cy - s * 0.72f, cx + s * 0.38f, cy + s * 0.72f, icoPaint);
            } else if (iconType == ICON_TORCH) {
                c.drawCircle(cx, cy, s * 0.36f, icoPaint);
                for (int a = 0; a < 360; a += 45) {
                    double radA = Math.toRadians(a);
                    float x1 = cx + (float) Math.cos(radA) * s * 0.62f;
                    float y1 = cy + (float) Math.sin(radA) * s * 0.62f;
                    float x2 = cx + (float) Math.cos(radA) * s * 0.92f;
                    float y2 = cy + (float) Math.sin(radA) * s * 0.92f;
                    c.drawLine(x1, y1, x2, y2, icoPaint);
                }
            }
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }
    }

    // ===== 4. TACTILE DTMF DIGIT BUTTON =====
    private class TactileDigitBtn extends TextView {
        TactileDigitBtn(Context ctx, String txt) {
            super(ctx);
            setText(txt);
            setTextColor(colText);
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            setGravity(Gravity.CENTER);
            GradientDrawable d = new GradientDrawable();
            d.setColor(colCardElev);
            d.setCornerRadius(dp(18));
            d.setStroke(dp(1), colRimLight);
            setBackground(d);
        }
    }
}
