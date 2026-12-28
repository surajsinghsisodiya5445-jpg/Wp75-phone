package com.suraj.wpphone;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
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
import android.telecom.VideoProfile;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class WpInCallActivity extends Activity {

    // Creamish-White Minimalist Palette (Photo 2 inspired — NEVER black!)
    private static final int COL_BG = Color.parseColor("#F5F5F3");
    private static final int COL_CARD = Color.parseColor("#FFFFFF");
    private static final int COL_CARD_SOFT = Color.parseColor("#EFEFED");
    private static final int COL_TEXT = Color.parseColor("#1C1E21");
    private static final int COL_MUTED = Color.parseColor("#7A7F87");
    private static final int COL_SHADOW = Color.parseColor("#20141B24");
    private static final int COL_RIM = Color.parseColor("#FFFFFFFF");
    private static final int COL_ACTIVE_BG = Color.parseColor("#23262B");
    private static final int COL_RED = Color.parseColor("#EB3B30");
    private static final int COL_RED_SHADOW = Color.parseColor("#4CEB3B30");
    private static final int COL_GREEN = Color.parseColor("#24B85A");
    private static final int COL_GREEN_SHADOW = Color.parseColor("#4C24B85A");

    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TextView tvStatus, tvName, tvNumber, tvDtmfDisplay;
    private LinearLayout incomingRow, activeGridWrap, dtmfWrap, morePanel;
    private CreamCircleBtn btnAudio, btnVideo, btnMute, btnMore, btnEnd, btnKeypad;
    private TextView moreHoldItem, moreBtItem;

    private boolean isSpeaker = false;
    private boolean isMuted = false;
    private boolean isHeld = false;
    private boolean isBluetooth = false;
    private boolean isKeypadOpen = false;
    private boolean isMoreOpen = false;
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
        setupWindow();
        acquireProximityLock();
        setContentView(buildUi());

        Call call = getCurrentCallSafe();
        if (call != null) {
            bindCall(call);
        } else {
            String num = getIntent().getStringExtra("phone");
            String name = getIntent().getStringExtra("name");
            applyIdentity(name, num, "Calling...");
            lookupContactNameAsync(num);
        }
        mainHandler.post(syncLoop);
    }

    @Override
    protected void onDestroy() {
        releaseProximityLock();
        mainHandler.removeCallbacks(syncLoop);
        ioPool.shutdownNow();
        super.onDestroy();
    }

    private void setupWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        Window w = getWindow();
        w.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        );
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            w.setStatusBarColor(COL_BG);
            w.setNavigationBarColor(COL_BG);
            View decor = w.getDecorView();
            int flags = decor.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        }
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
        root.setBackgroundColor(COL_BG);

        LinearLayout mainCol = new LinearLayout(this);
        mainCol.setOrientation(LinearLayout.VERTICAL);
        mainCol.setGravity(Gravity.CENTER_HORIZONTAL);
        mainCol.setPadding(dp(24), dp(64), dp(24), dp(42));
        root.addView(mainCol, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        // Top Pill: Call Timer / Status
        tvStatus = new TextView(this);
        tvStatus.setText("Calling...");
        tvStatus.setTextColor(COL_MUTED);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvStatus.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tvStatus.setGravity(Gravity.CENTER);
        tvStatus.setPadding(dp(16), dp(6), dp(16), dp(6));
        GradientDrawable statusPill = new GradientDrawable();
        statusPill.setColor(COL_CARD);
        statusPill.setCornerRadius(dp(99));
        tvStatus.setBackground(statusPill);
        tvStatus.setElevation(dp(4));
        mainCol.addView(tvStatus, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        // Clean Balanced Caller Name (Not too giant, not too small)
        tvName = new TextView(this);
        tvName.setTextColor(COL_TEXT);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34);
        tvName.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tvName.setLetterSpacing(-0.02f);
        tvName.setGravity(Gravity.CENTER);
        tvName.setMaxLines(2);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        nameLp.topMargin = dp(20);
        mainCol.addView(tvName, nameLp);

        // Phone Number Below Name
        tvNumber = new TextView(this);
        tvNumber.setTextColor(COL_MUTED);
        tvNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvNumber.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        numLp.topMargin = dp(6);
        mainCol.addView(tvNumber, numLp);

        // Clean Gap
        mainCol.addView(new View(this), new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        // 1. INCOMING CALL ROW (Decline Red + Accept Green)
        incomingRow = new LinearLayout(this);
        incomingRow.setOrientation(LinearLayout.HORIZONTAL);
        incomingRow.setGravity(Gravity.CENTER);
        incomingRow.setVisibility(View.GONE);
        incomingRow.setClipChildren(false);
        incomingRow.setClipToPadding(false);

        CreamCircleBtn btnDecline = new CreamCircleBtn(this, CreamCircleBtn.ICON_END, CreamCircleBtn.STYLE_RED);
        btnDecline.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.reject(false, null);
            finish();
        });
        LinearLayout decWrap = wrapWithLabel(btnDecline, "Decline", 72);
        incomingRow.addView(decWrap);

        CreamCircleBtn btnAccept = new CreamCircleBtn(this, CreamCircleBtn.ICON_ACCEPT, CreamCircleBtn.STYLE_GREEN);
        btnAccept.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.answer(0);
        });
        LinearLayout accWrap = wrapWithLabel(btnAccept, "Accept", 0);
        incomingRow.addView(accWrap);
        mainCol.addView(incomingRow);

        // 2. MORE OPTIONS PANEL (Opens cleanly above 6-icon grid when "..." is tapped)
        morePanel = new CreamSurfaceCard(this);
        morePanel.setOrientation(LinearLayout.VERTICAL);
        morePanel.setPadding(dp(18), dp(12), dp(18), dp(12));
        morePanel.setVisibility(View.GONE);

        moreHoldItem = makeMoreRow("Hold Call", v -> {
            Call c = getCurrentCallSafe();
            if (c == null) return;
            isHeld = !isHeld;
            if (isHeld) c.hold(); else c.unhold();
            moreHoldItem.setText(isHeld ? "Resume Call  •  On Hold" : "Hold Call");
            moreHoldItem.setTextColor(isHeld ? COL_RED : COL_TEXT);
        });
        morePanel.addView(moreHoldItem);
        morePanel.addView(makeDivider());

        moreBtItem = makeMoreRow("Switch Audio (Earpiece / Bluetooth)", v -> {
            isBluetooth = !isBluetooth;
            int route = isBluetooth ? CallAudioState.ROUTE_BLUETOOTH : CallAudioState.ROUTE_EARPIECE;
            invokeServiceVoid("setAudioRoute", new Class<?>[]{int.class}, new Object[]{route});
            moreBtItem.setText(isBluetooth ? "Audio: Bluetooth" : "Audio: Earpiece");
        });
        morePanel.addView(moreBtItem);
        morePanel.addView(makeDivider());

        TextView moreAdd = makeMoreRow("Add Call / Open Dialer", v -> {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        });
        morePanel.addView(moreAdd);

        LinearLayout.LayoutParams mpLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        mpLp.bottomMargin = dp(18);
        mainCol.addView(morePanel, mpLp);

        // 3. WORKING DTMF KEYPAD (Creamish-White Card)
        dtmfWrap = new CreamSurfaceCard(this);
        dtmfWrap.setOrientation(LinearLayout.VERTICAL);
        dtmfWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        dtmfWrap.setPadding(dp(18), dp(16), dp(18), dp(14));
        dtmfWrap.setVisibility(View.GONE);

        tvDtmfDisplay = new TextView(this);
        tvDtmfDisplay.setTextColor(COL_TEXT);
        tvDtmfDisplay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        tvDtmfDisplay.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvDtmfDisplay.setGravity(Gravity.CENTER);
        tvDtmfDisplay.setSingleLine(true);
        LinearLayout.LayoutParams ddLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(34)
        );
        ddLp.bottomMargin = dp(8);
        dtmfWrap.addView(tvDtmfDisplay, ddLp);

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
                TextView kBtn = makeDigitBtn(rowKeys[j]);
                kBtn.setOnClickListener(v -> sendDtmf(digit));
                LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(dp(64), dp(50));
                if (j < 2) kLp.rightMargin = dp(14);
                kRow.addView(kBtn, kLp);
            }
            dtmfWrap.addView(kRow);
        }

        TextView btnHidePad = new TextView(this);
        btnHidePad.setText("Hide Keypad");
        btnHidePad.setTextColor(COL_TEXT);
        btnHidePad.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btnHidePad.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btnHidePad.setPadding(dp(16), dp(6), dp(16), dp(4));
        btnHidePad.setOnClickListener(v -> toggleKeypad(false));
        dtmfWrap.addView(btnHidePad);
        mainCol.addView(dtmfWrap, mpLp);

        // 4. ACTIVE 6-ICON GRID (Exact Photo 1 Layout in Photo 2 Creamish-White Style!)
        // Row 1: Audio | Video Call | Mute
        // Row 2: More  | End (Red)  | Keypad
        activeGridWrap = new LinearLayout(this);
        activeGridWrap.setOrientation(LinearLayout.VERTICAL);
        activeGridWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        activeGridWrap.setClipChildren(false);
        activeGridWrap.setClipToPadding(false);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER);
        row1.setClipChildren(false);

        btnAudio = new CreamCircleBtn(this, CreamCircleBtn.ICON_SPEAKER, CreamCircleBtn.STYLE_CREAM);
        btnVideo = new CreamCircleBtn(this, CreamCircleBtn.ICON_VIDEO, CreamCircleBtn.STYLE_CREAM);
        btnMute = new CreamCircleBtn(this, CreamCircleBtn.ICON_MUTE, CreamCircleBtn.STYLE_CREAM);

        row1.addView(wrapWithLabel(btnAudio, "Audio", 24));
        row1.addView(wrapWithLabel(btnVideo, "Video Call", 24));
        row1.addView(wrapWithLabel(btnMute, "Mute", 0));
        activeGridWrap.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER);
        row2.setClipChildren(false);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        r2Lp.topMargin = dp(20);
        row2.setLayoutParams(r2Lp);

        btnMore = new CreamCircleBtn(this, CreamCircleBtn.ICON_MORE, CreamCircleBtn.STYLE_CREAM);
        btnEnd = new CreamCircleBtn(this, CreamCircleBtn.ICON_END, CreamCircleBtn.STYLE_RED);
        btnKeypad = new CreamCircleBtn(this, CreamCircleBtn.ICON_KEYPAD, CreamCircleBtn.STYLE_CREAM);

        row2.addView(wrapWithLabel(btnMore, "More", 24));
        row2.addView(wrapWithLabel(btnEnd, "End", 24));
        row2.addView(wrapWithLabel(btnKeypad, "Keypad", 0));
        activeGridWrap.addView(row2);

        mainCol.addView(activeGridWrap);
        wireActions();
        return root;
    }

    private void wireActions() {
        btnAudio.setOnClickListener(v -> {
            isSpeaker = !isSpeaker;
            int route = isSpeaker ? CallAudioState.ROUTE_SPEAKER : CallAudioState.ROUTE_EARPIECE;
            boolean ok = invokeServiceVoid("setAudioRoute", new Class<?>[]{int.class}, new Object[]{route});
            if (!ok) {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) am.setSpeakerphoneOn(isSpeaker);
            }
            btnAudio.setActive(isSpeaker);
        });

        btnVideo.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null && c.getVideoCall() != null) {
                try {
                    c.getVideoCall().sendSessionModifyRequest(new VideoProfile(VideoProfile.STATE_BIDIRECTIONAL));
                    Toast.makeText(this, "Requesting Video Call...", Toast.LENGTH_SHORT).show();
                    return;
                } catch (Exception ignored) {
                }
            }
            Toast.makeText(this, "Carrier video call not available on this line", Toast.LENGTH_SHORT).show();
        });

        btnMute.setOnClickListener(v -> {
            isMuted = !isMuted;
            boolean ok = invokeServiceVoid("setMuted", new Class<?>[]{boolean.class}, new Object[]{isMuted});
            if (!ok) {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) am.setMicrophoneMute(isMuted);
            }
            btnMute.setActive(isMuted);
        });

        btnMore.setOnClickListener(v -> {
            isMoreOpen = !isMoreOpen;
            if (isMoreOpen) {
                isKeypadOpen = false;
                dtmfWrap.setVisibility(View.GONE);
                btnKeypad.setActive(false);
            }
            morePanel.setVisibility(isMoreOpen ? View.VISIBLE : View.GONE);
            btnMore.setActive(isMoreOpen);
        });

        btnEnd.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.disconnect();
            finish();
        });

        btnKeypad.setOnClickListener(v -> toggleKeypad(!isKeypadOpen));
    }

    private void toggleKeypad(boolean show) {
        isKeypadOpen = show;
        if (show) {
            isMoreOpen = false;
            morePanel.setVisibility(View.GONE);
            btnMore.setActive(false);
        }
        dtmfWrap.setVisibility(show ? View.VISIBLE : View.GONE);
        btnKeypad.setActive(show);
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

    private LinearLayout wrapWithLabel(View btn, String label, int rightMarginDp) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        if (rightMarginDp > 0) wLp.rightMargin = dp(rightMarginDp);
        wrap.setLayoutParams(wLp);

        wrap.addView(btn, new LinearLayout.LayoutParams(dp(78), dp(78)));

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(COL_MUTED);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        lbl.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lLp.topMargin = dp(6);
        wrap.addView(lbl, lLp);
        return wrap;
    }

    private TextView makeMoreRow(String text, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setPadding(dp(4), dp(12), dp(4), dp(12));
        tv.setOnClickListener(click);
        return tv;
    }

    private View makeDivider() {
        View v = new View(this);
        v.setBackgroundColor(Color.parseColor("#14000000"));
        v.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    private TextView makeDigitBtn(String txt) {
        TextView tv = new TextView(this);
        tv.setText(txt);
        tv.setTextColor(COL_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setColor(COL_CARD_SOFT);
        d.setCornerRadius(dp(16));
        tv.setBackground(d);
        return tv;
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
            activeGridWrap.setVisibility(View.GONE);
            morePanel.setVisibility(View.GONE);
            dtmfWrap.setVisibility(View.GONE);
            applyIdentity(caller, num, "Incoming Call");
        } else if (state == Call.STATE_ACTIVE) {
            incomingRow.setVisibility(View.GONE);
            activeGridWrap.setVisibility(View.VISIBLE);
            if (callStartMs == 0L) callStartMs = System.currentTimeMillis();
            long sec = Math.max(0L, (System.currentTimeMillis() - callStartMs) / 1000L);
            applyIdentity(caller, num, String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L));
        } else if (state == Call.STATE_DISCONNECTED) {
            finish();
            return;
        } else {
            incomingRow.setVisibility(View.GONE);
            activeGridWrap.setVisibility(View.VISIBLE);
            applyIdentity(caller, num, state == Call.STATE_HOLDING ? "On Hold" : "Calling...");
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

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ===== CREAMISH-WHITE ELEVATED CARD (Photo 2 Minimalist Depth) =====
    private class CreamSurfaceCard extends LinearLayout {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        CreamSurfaceCard(Context ctx) {
            super(ctx);
            setWillNotDraw(false);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        @Override
        protected void onDraw(Canvas c) {
            float pad = dp(8);
            rect.set(pad, pad, getWidth() - pad, getHeight() - pad);
            float r = dp(24);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(COL_CARD);
            paint.setShadowLayer(dp(16), 0, dp(8), COL_SHADOW);
            c.drawRoundRect(rect, r, r, paint);

            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(dp(1));
            rimPaint.setColor(COL_RIM);
            c.drawRoundRect(rect, r, r, rimPaint);
            super.onDraw(c);
        }

        private float dp(float v) { return v * getResources().getDisplayMetrics().density; }
    }

    // ===== MINIMALIST CREAMISH-WHITE / RED / GREEN TACTILE CIRCLE BUTTON =====
    private class CreamCircleBtn extends View {
        static final int ICON_SPEAKER = 1;
        static final int ICON_VIDEO = 2;
        static final int ICON_MUTE = 3;
        static final int ICON_MORE = 4;
        static final int ICON_END = 5;
        static final int ICON_KEYPAD = 6;
        static final int ICON_ACCEPT = 7;

        static final int STYLE_CREAM = 0;
        static final int STYLE_RED = 1;
        static final int STYLE_GREEN = 2;

        private final int iconType;
        private final int style;
        private boolean active = false;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint icoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();

        CreamCircleBtn(Context ctx, int iconType, int style) {
            super(ctx);
            this.iconType = iconType;
            this.style = style;
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            setClickable(true);
        }

        void setActive(boolean a) { this.active = a; invalidate(); }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                animate().scaleX(0.91f).scaleY(0.91f).setDuration(80).start();
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                animate().scaleX(1f).scaleY(1f).setDuration(130).start();
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float rad = Math.min(cx, cy) - dp(8);

            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setShader(null);
            if (style == STYLE_RED) {
                bgPaint.setColor(COL_RED);
                bgPaint.setShadowLayer(dp(12), 0, dp(7), COL_RED_SHADOW);
            } else if (style == STYLE_GREEN) {
                bgPaint.setColor(COL_GREEN);
                bgPaint.setShadowLayer(dp(12), 0, dp(7), COL_GREEN_SHADOW);
            } else if (active) {
                bgPaint.setColor(COL_ACTIVE_BG);
                bgPaint.setShadowLayer(dp(10), 0, dp(6), COL_SHADOW);
            } else {
                bgPaint.setShader(new LinearGradient(cx, cy - rad, cx, cy + rad,
                    Color.parseColor("#FFFFFF"), Color.parseColor("#F1F1EE"), Shader.TileMode.CLAMP));
                bgPaint.setShadowLayer(dp(12), 0, dp(7), COL_SHADOW);
            }
            c.drawCircle(cx, cy, rad, bgPaint);

            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(dp(1.2f));
            rimPaint.setColor(style == STYLE_CREAM && !active ? COL_RIM : Color.parseColor("#33FFFFFF"));
            c.drawCircle(cx, cy, rad, rimPaint);

            int strokeCol = (style != STYLE_CREAM || active) ? Color.WHITE : COL_TEXT;
            icoPaint.setColor(strokeCol);
            icoPaint.setStyle(Paint.Style.STROKE);
            icoPaint.setStrokeWidth(dp(2.1f));
            icoPaint.setStrokeCap(Paint.Cap.ROUND);
            icoPaint.setStrokeJoin(Paint.Join.ROUND);

            float s = dp(11);
            if (iconType == ICON_SPEAKER) {
                Path p = new Path();
                p.moveTo(cx - s * 0.85f, cy - s * 0.30f);
                p.lineTo(cx - s * 0.42f, cy - s * 0.30f);
                p.lineTo(cx + s * 0.08f, cy - s * 0.74f);
                p.lineTo(cx + s * 0.08f, cy + s * 0.74f);
                p.lineTo(cx - s * 0.42f, cy + s * 0.30f);
                p.lineTo(cx - s * 0.85f, cy + s * 0.30f);
                p.close();
                c.drawPath(p, icoPaint);
                oval.set(cx + s * 0.14f, cy - s * 0.42f, cx + s * 0.62f, cy + s * 0.42f);
                c.drawArc(oval, -50, 100, false, icoPaint);
                oval.set(cx + s * 0.28f, cy - s * 0.74f, cx + s * 0.92f, cy + s * 0.74f);
                c.drawArc(oval, -50, 100, false, icoPaint);
            } else if (iconType == ICON_VIDEO) {
                oval.set(cx - s * 0.88f, cy - s * 0.52f, cx + s * 0.28f, cy + s * 0.52f);
                c.drawRoundRect(oval, dp(3.5f), dp(3.5f), icoPaint);
                Path tri = new Path();
                tri.moveTo(cx + s * 0.32f, cy - s * 0.16f);
                tri.lineTo(cx + s * 0.88f, cy - s * 0.46f);
                tri.lineTo(cx + s * 0.88f, cy + s * 0.46f);
                tri.lineTo(cx + s * 0.32f, cy + s * 0.16f);
                tri.close();
                c.drawPath(tri, icoPaint);
            } else if (iconType == ICON_MUTE) {
                oval.set(cx - s * 0.36f, cy - s * 0.90f, cx + s * 0.36f, cy + s * 0.14f);
                c.drawRoundRect(oval, s * 0.36f, s * 0.36f, icoPaint);
                oval.set(cx - s * 0.70f, cy - s * 0.32f, cx + s * 0.70f, cy + s * 0.52f);
                c.drawArc(oval, 0, 180, false, icoPaint);
                c.drawLine(cx, cy + s * 0.52f, cx, cy + s * 0.90f, icoPaint);
                if (active) {
                    c.drawLine(cx - s * 0.82f, cy - s * 0.82f, cx + s * 0.82f, cy + s * 0.82f, icoPaint);
                }
            } else if (iconType == ICON_MORE) {
                icoPaint.setStyle(Paint.Style.FILL);
                float g = s * 0.58f;
                c.drawCircle(cx - g, cy, dp(2.3f), icoPaint);
                c.drawCircle(cx, cy, dp(2.3f), icoPaint);
                c.drawCircle(cx + g, cy, dp(2.3f), icoPaint);
            } else if (iconType == ICON_KEYPAD) {
                icoPaint.setStyle(Paint.Style.FILL);
                float g = s * 0.58f;
                for (int r = -1; r <= 1; r++) {
                    for (int col = -1; col <= 1; col++) {
                        c.drawCircle(cx + col * g, cy + r * g, dp(2.1f), icoPaint);
                    }
                }
            } else if (iconType == ICON_END || iconType == ICON_ACCEPT) {
                drawHandset(c, cx, cy, dp(13), iconType == ICON_END);
            }
        }

        private void drawHandset(Canvas c, float cx, float cy, float s, boolean hangup) {
            c.save();
            c.translate(cx, cy);
            c.rotate(hangup ? 135f : -12f);
            icoPaint.setStyle(Paint.Style.FILL);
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
            c.drawPath(p, icoPaint);
            c.restore();
        }

        private float dp(float v) { return v * getResources().getDisplayMetrics().density; }
    }
}
