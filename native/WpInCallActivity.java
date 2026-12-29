package com.suraj.wpphone;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaRecorder;
import android.os.Environment;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.ContactsContract;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.VideoProfile;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.lang.reflect.Method;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class WpInCallActivity extends Activity implements WpInCallService.CallStateListener {

    public static volatile boolean isInForeground = false;

    // 10 Bright Accents matching index.html exactly
    private static final int[][] ACCENTS = {
        {Color.parseColor("#007AFF"), Color.parseColor("#0055D4")},
        {Color.parseColor("#10B981"), Color.parseColor("#059669")},
        {Color.parseColor("#FF3B30"), Color.parseColor("#D70015")},
        {Color.parseColor("#FF9500"), Color.parseColor("#E07000")},
        {Color.parseColor("#8B5CF6"), Color.parseColor("#6D28D9")},
        {Color.parseColor("#06B6D4"), Color.parseColor("#0891B2")},
        {Color.parseColor("#EC4899"), Color.parseColor("#DB2777")},
        {Color.parseColor("#F59E0B"), Color.parseColor("#D97706")},
        {Color.parseColor("#6366F1"), Color.parseColor("#4F46E5")},
        {Color.parseColor("#84CC16"), Color.parseColor("#65A30D")}
    };

    // Dynamic palette interpolated directly from index.html's sky slider (0..100) & accentIdx (0..9)
    private int colBg, colBgLight, colBgBot, colSurface, colSurfaceElev, colInset;
    private int colText, colMuted, colShadowDark, colShadowLight, colRim, colHairline;
    private int colAccent, colAccent2, colAccentShadow;
    private boolean isLightSurface = true;
    private boolean hapticEnabled = true;

    private static final int COL_RED = Color.parseColor("#FF3B30");
    private static final int COL_RED_2 = Color.parseColor("#D9261C");
    private static final int COL_RED_SHADOW = Color.parseColor("#66FF3B30");
    private static final int COL_GREEN = Color.parseColor("#2ED56F");
    private static final int COL_GREEN_2 = Color.parseColor("#16A34A");
    private static final int COL_GREEN_SHADOW = Color.parseColor("#6616A34A");

    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TextView tvStatus, tvName, tvNumber, tvDtmfDisplay, tvSecondCallPill, btnQuickReply;
    private TextView lblAudio, tvPadCaller, tvPadStatus;
    private TextView moreRecordItem, moreHoldItem, moreAudioItem, moreSwapItem, moreMergeItem;
    private TextView tvVoiceFocus;
    private MediaRecorder mediaRecorder = null;
    private boolean isRecording = false;
    private boolean autoRecordTriggered = false;
    private int uiMode = 0; // 0=Glass,1=Neu,2=Drop,3=Glow,4=Gradient,5=OuterGlow,6=InnerShadow,7=Bevel,8=Satin,9=Texture
    private boolean isGlassMode = true;
    private static BitmapShader cachedGrainShader = null;
    private FrameLayout rootView;
    private AmbientBgDrawable rootBgDrawable;
    private final java.util.List<TextView> moreRowsList = new java.util.ArrayList<>();
    private final java.util.List<View> moreDivsList = new java.util.ArrayList<>();
    private final java.util.List<View> themedViewsList = new java.util.ArrayList<>();
    private int lastAppliedThemeHash = 0;
    private View moreSecondCallDiv1, moreSecondCallDiv2;
    private LinearLayout mainCallView, keypadView, incomingRow, activeGridWrap, morePanel;
    private NeoCircleBtn btnAudio, btnVideo, btnMute, btnMore, btnEnd, btnKeypad;
    private NeoCircleBtn btnPadSpeaker, btnPadEnd, btnPadHide;
    private NeoCircleBtn btnIncomingDecline, btnIncomingAccept;

    private int currentAudioRoute = CallAudioState.ROUTE_EARPIECE;
    private boolean isMuted = false;
    private boolean isHeld = false;
    private boolean isKeypadOpen = false;
    private boolean isMoreOpen = false;
    private long callStartMs = 0L;
    private long lastNameTapMs = 0L;

    private String currentNumber = "";
    private String currentFormattedNum = "";
    private String resolvedForKey = "";
    private String resolvedName = "";
    private String lookupInFlightKey = "";
    private String currentDisplayName = "Unknown";
    private String currentStatusText = "Calling...";

    private final StringBuilder dtmfBuffer = new StringBuilder();
    private PowerManager.WakeLock proximityLock = null;
    private ValueAnimator pulseAnim = null;

    private final Runnable timerTick = new Runnable() {
        @Override
        public void run() {
            Call call = WpInCallService.currentCall;
            if (call != null) {
                bindCall(call);
            }
            mainHandler.postDelayed(this, 500L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        loadLiveThemeFromPrefs();
        setupWindow();
        setContentView(buildUi());
        handleIncomingIntent(getIntent());
        WpInCallService.listener = this;
        syncAudioStateFromService();
        mainHandler.post(timerTick);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        isInForeground = true;
        WpInCallService.listener = this;
        WpInCallService.onUiVisibilityChanged(true);
        loadLiveThemeFromPrefs();
        int curThemeHash = (uiMode * 31) ^ colBg ^ colAccent ^ (hapticEnabled ? 1 : 0);
        if (curThemeHash != lastAppliedThemeHash) {
            applyDynamicThemeToAllViews();
        }
        syncAudioStateFromService();
        Call call = WpInCallService.currentCall;
        if (call != null) {
            bindCall(call);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            Call c = WpInCallService.currentCall;
            if (c != null && c.getState() == Call.STATE_RINGING) {
                WpInCallService.silenceRinger(this);
                Toast.makeText(this, "Ringer silenced", Toast.LENGTH_SHORT).show();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (isKeypadOpen) {
            toggleKeypad(false);
            return;
        }
        if (isMoreOpen) {
            isMoreOpen = false;
            morePanel.setVisibility(View.GONE);
            btnMore.setActive(false);
            return;
        }
        // Minimize active call cleanly so Samsung/Android Green Status Bar Chip stays active
        moveTaskToBack(true);
    }

    @Override
    protected void onPause() {
        isInForeground = false;
        WpInCallService.onUiVisibilityChanged(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        isInForeground = false;
        if (WpInCallService.listener == this) {
            WpInCallService.listener = null;
        }
        WpInCallService.onUiVisibilityChanged(false);
        if (pulseAnim != null) {
            pulseAnim.cancel();
            pulseAnim = null;
        }
        stopCallRecording();
        releaseProximityLock();
        mainHandler.removeCallbacks(timerTick);
        ioPool.shutdownNow();
        super.onDestroy();
    }

    // ===== LIVE CALLBACKS FROM WpInCallService (Instant 0ms state updates!) =====
    @Override
    public void onCallStateChanged(Call call, int state) {
        mainHandler.post(() -> {
            if (isFinishing()) return;
            bindCall(call);
        });
    }

    @Override
    public void onAudioStateChanged(boolean muted, int route) {
        mainHandler.post(() -> {
            if (isFinishing()) return;
            isMuted = muted;
            currentAudioRoute = route;
            applyAudioUiState();
            updateProximityForRoute();
        });
    }

    @Override
    public void onCallRemoved() {
        mainHandler.post(() -> {
            if (!isFinishing()) finish();
        });
    }

    // ===== EXACT SKY (0..100) + 10 ACCENT INTERPOLATOR MATCHING index.html =====
    private void loadLiveThemeFromPrefs() {
        SharedPreferences sp = getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
        float sky = Math.max(0f, Math.min(100f, sp.getFloat("theme_sky", 0f)));
        int accIdx = Math.max(0, Math.min(ACCENTS.length - 1, sp.getInt("theme_accent_idx", 0)));
        hapticEnabled = sp.getBoolean("haptic_on", true);
        int fallbackMode = sp.getBoolean("glass_mode", true) ? 0 : 1;
        uiMode = Math.max(0, Math.min(9, sp.getInt("theme_ui_mode", fallbackMode)));
        isGlassMode = (uiMode == 0);

        colAccent = ACCENTS[accIdx][0];
        colAccent2 = ACCENTS[accIdx][1];
        colAccentShadow = Color.argb(96, Color.red(colAccent), Color.green(colAccent), Color.blue(colAccent));

        isLightSurface = sky < 70f;

        // Exact RGB keyframes from index.html: Day (0) -> Shaam (50) -> Night (100)
        int[] dBg = {232,238,245}, sBg = {236,216,204}, nBg = {13,16,23};
        int[] dBgL = {245,249,254}, sBgL = {250,231,218}, nBgL = {22,28,44};
        int[] dBgB = {221,230,242}, sBgB = {226,200,188}, nBgB = {10,12,18};
        int[] dSurf = {242,246,251}, sSurf = {245,227,214}, nSurf = {21,25,35};
        int[] dElev = {255,255,255}, sElev = {252,238,228}, nElev = {30,36,50};
        int[] dIns = {223,231,241}, sIns = {222,197,182}, nIns = {10,12,18};
        int[] dTxt = {15,23,42}, sTxt = {46,26,22}, nTxt = {248,250,252};
        int[] dMut = {100,116,139}, sMut = {122,86,74}, nMut = {148,163,184};
        int[] dShD = {132,150,178,122}, sShD = {156,104,82,112}, nShD = {0,0,0,175};
        int[] dShL = {255,255,255,245}, sShL = {255,244,234,215}, nShL = {255,255,255,14};
        int[] dRim = {255,255,255,240}, sRim = {255,246,238,210}, nRim = {255,255,255,26};

        boolean firstHalf = sky <= 50f;
        float t = firstHalf ? (sky / 50f) : ((sky - 50f) / 50f);

        colBg = lerpRgb(firstHalf ? dBg : sBg, firstHalf ? sBg : nBg, t);
        colBgLight = lerpRgb(firstHalf ? dBgL : sBgL, firstHalf ? sBgL : nBgL, t);
        colBgBot = lerpRgb(firstHalf ? dBgB : sBgB, firstHalf ? sBgB : nBgB, t);
        colSurface = lerpRgb(firstHalf ? dSurf : sSurf, firstHalf ? sSurf : nSurf, t);
        colSurfaceElev = lerpRgb(firstHalf ? dElev : sElev, firstHalf ? sElev : nElev, t);
        colInset = lerpRgb(firstHalf ? dIns : sIns, firstHalf ? sIns : nIns, t);
        colText = lerpRgb(firstHalf ? dTxt : sTxt, firstHalf ? sTxt : nTxt, t);
        colMuted = lerpRgb(firstHalf ? dMut : sMut, firstHalf ? sMut : nMut, t);
        colShadowDark = lerpRgba(firstHalf ? dShD : sShD, firstHalf ? sShD : nShD, t);
        colShadowLight = lerpRgba(firstHalf ? dShL : sShL, firstHalf ? sShL : nShL, t);
        colRim = lerpRgba(firstHalf ? dRim : sRim, firstHalf ? sRim : nRim, t);
        colHairline = isLightSurface ? Color.parseColor("#140F172A") : Color.parseColor("#18FFFFFF");
    }

    private int lerpRgb(int[] a, int[] b, float t) {
        int r = Math.round(a[0] + (b[0] - a[0]) * t);
        int g = Math.round(a[1] + (b[1] - a[1]) * t);
        int bl = Math.round(a[2] + (b[2] - a[2]) * t);
        return Color.rgb(r, g, bl);
    }

    private int lerpRgba(int[] a, int[] b, float t) {
        int r = Math.round(a[0] + (b[0] - a[0]) * t);
        int g = Math.round(a[1] + (b[1] - a[1]) * t);
        int bl = Math.round(a[2] + (b[2] - a[2]) * t);
        int al = Math.round(a[3] + (b[3] - a[3]) * t);
        return Color.argb(al, r, g, bl);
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
            w.setStatusBarColor(colBg);
            w.setNavigationBarColor(colBgBot);
            View decor = w.getDecorView();
            int flags = decor.getSystemUiVisibility();
            if (isLightSurface) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            } else {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    private void updateProximityForRoute() {
        // Smart proximity: keep screen ON when Speaker or Bluetooth is active!
        boolean earpieceActive = (currentAudioRoute == CallAudioState.ROUTE_EARPIECE);
        if (earpieceActive) {
            acquireProximityLock();
        } else {
            releaseProximityLock();
        }
    }

    private void acquireProximityLock() {
        try {
            if (proximityLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null && pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                    proximityLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "wpphone:proximity");
                }
            }
            if (proximityLock != null && !proximityLock.isHeld()) {
                proximityLock.acquire(60 * 60 * 1000L);
            }
        } catch (Exception ignored) {}
    }

    private void releaseProximityLock() {
        try {
            if (proximityLock != null && proximityLock.isHeld()) {
                proximityLock.release();
            }
        } catch (Exception ignored) {}
    }

    private void syncAudioStateFromService() {
        if (WpInCallService.instance != null) {
            CallAudioState st = WpInCallService.instance.getCallAudioState();
            if (st != null) {
                isMuted = st.isMuted();
                currentAudioRoute = st.getRoute();
            }
        }
        applyAudioUiState();
        updateProximityForRoute();
    }

    private void applyAudioUiState() {
        boolean isSpeaker = (currentAudioRoute == CallAudioState.ROUTE_SPEAKER);
        boolean isBt = (currentAudioRoute == CallAudioState.ROUTE_BLUETOOTH);
        if (btnAudio != null) btnAudio.setActive(isSpeaker || isBt);
        if (btnPadSpeaker != null) btnPadSpeaker.setActive(isSpeaker || isBt);
        if (lblAudio != null) {
            lblAudio.setText(isBt ? "Bluetooth" : (isSpeaker ? "Speaker" : "Audio"));
        }
        if (moreAudioItem != null) {
            String curLabel = isBt ? "Bluetooth" : (isSpeaker ? "Speaker" : "Earpiece");
            moreAudioItem.setText("Audio Route  •  " + curLabel);
        }
        if (btnMute != null) btnMute.setActive(isMuted);
    }

    private void handleIncomingIntent(Intent intent) {
        Call call = WpInCallService.currentCall;
        if (call != null) {
            bindCall(call);
        } else if (intent != null) {
            String phone = normalizePhone(intent.getStringExtra("phone"));
            String name = intent.getStringExtra("name");
            String key = lastTenDigits(phone);
            if (!key.isEmpty() && isRealName(name, phone)) {
                resolvedForKey = key;
                resolvedName = name.trim();
            }
            updateIdentityUi(phone, isRealName(name, phone) ? name.trim() : "", "Calling...");
            if (!key.isEmpty()) lookupContactNameAsync(phone, key);
        }
    }

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        rootView = root;
        rootBgDrawable = new AmbientBgDrawable();
        root.setBackground(rootBgDrawable);

        // ========== PAGE A: MAIN CALL / INCOMING VIEW ==========
        mainCallView = new LinearLayout(this);
        mainCallView.setOrientation(LinearLayout.VERTICAL);
        mainCallView.setGravity(Gravity.CENTER_HORIZONTAL);
        mainCallView.setClipChildren(false);
        mainCallView.setClipToPadding(false);
        mainCallView.setPadding(dp(20), dp(68), dp(20), dp(36));

        LinearLayout topPillRow = new LinearLayout(this);
        topPillRow.setOrientation(LinearLayout.HORIZONTAL);
        topPillRow.setGravity(Gravity.CENTER);
        topPillRow.setClipChildren(false);
        topPillRow.setClipToPadding(false);

        tvVoiceFocus = new TextView(this);
        tvVoiceFocus.setText(WpInCallService.isVoiceFocusOn ? "Voice Focus ON" : "Voice Focus OFF");
        tvVoiceFocus.setTextColor(WpInCallService.isVoiceFocusOn ? colAccent : colMuted);
        tvVoiceFocus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvVoiceFocus.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvVoiceFocus.setGravity(Gravity.CENTER);
        tvVoiceFocus.setPadding(dp(14), dp(8), dp(14), dp(8));
        tvVoiceFocus.setBackground(makeNeoPillDrawable(colSurface, colRim, 99));
        tvVoiceFocus.setElevation(dp(3));
        tvVoiceFocus.setOnClickListener(v -> {
            buzz(v);
            boolean on = WpInCallService.toggleVoiceFocus();
            tvVoiceFocus.setText(on ? "Voice Focus ON" : "Voice Focus OFF");
            tvVoiceFocus.setTextColor(uiMode == 4 ? Color.WHITE : (on ? colAccent : colMuted));
            Toast.makeText(this, on ? "Voice Focus ON" : "Voice Focus OFF", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams vfLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        vfLp.rightMargin = dp(10);
        topPillRow.addView(tvVoiceFocus, vfLp);

        tvStatus = new TextView(this);
        tvStatus.setText("Calling...");
        tvStatus.setTextColor(colMuted);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvStatus.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tvStatus.setGravity(Gravity.CENTER);
        tvStatus.setPadding(dp(18), dp(8), dp(18), dp(8));
        tvStatus.setBackground(makeNeoPillDrawable(colSurface, colRim, 99));
        tvStatus.setElevation(dp(3));
        topPillRow.addView(tvStatus, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        mainCallView.addView(topPillRow, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        tvName = new TextView(this);
        tvName.setTextColor(colText);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 33);
        tvName.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tvName.setLetterSpacing(-0.02f);
        tvName.setGravity(Gravity.CENTER);
        tvName.setMaxLines(2);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        nameLp.topMargin = dp(22);
        mainCallView.addView(tvName, nameLp);

        tvNumber = new TextView(this);
        tvNumber.setTextColor(colMuted);
        tvNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvNumber.setLetterSpacing(0.02f);
        tvNumber.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        numLp.topMargin = dp(6);
        mainCallView.addView(tvNumber, numLp);

        tvSecondCallPill = new TextView(this);
        tvSecondCallPill.setTextColor(colAccent);
        tvSecondCallPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvSecondCallPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvSecondCallPill.setGravity(Gravity.CENTER);
        tvSecondCallPill.setPadding(dp(16), dp(7), dp(16), dp(7));
        tvSecondCallPill.setBackground(makeNeoPillDrawable(colSurface, colRim, 99));
        tvSecondCallPill.setElevation(dp(3));
        tvSecondCallPill.setVisibility(View.GONE);
        tvSecondCallPill.setOnClickListener(v -> {
            buzz(v);
            WpInCallService.swapCalls();
        });
        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        secLp.topMargin = dp(14);
        mainCallView.addView(tvSecondCallPill, secLp);

        mainCallView.addView(new View(this), new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        // MORE ("...") OPTIONS CARD
        morePanel = new NeoCardView(this);
        morePanel.setOrientation(LinearLayout.VERTICAL);
        morePanel.setPadding(dp(22), dp(14), dp(22), dp(14));
        morePanel.setVisibility(View.GONE);

        moreRecordItem = makeMoreRow("Record Call", v -> {
            buzz(v);
            toggleCallRecording();
        });
        morePanel.addView(moreRecordItem);
        morePanel.addView(makeDivider());

        moreHoldItem = makeMoreRow("Hold Call", v -> {
            buzz(v);
            isHeld = WpInCallService.toggleHold();
            moreHoldItem.setText(isHeld ? "Resume Call  •  On Hold" : "Hold Call");
            moreHoldItem.setTextColor(isHeld ? (uiMode == 4 ? Color.parseColor("#FFE4E6") : COL_RED) : (uiMode == 4 ? Color.WHITE : colText));
        });
        morePanel.addView(moreHoldItem);
        morePanel.addView(makeDivider());

        TextView moreViewContact = makeMoreRow("View Contact", v -> {
            buzz(v);
            openViewContact();
        });
        morePanel.addView(moreViewContact);
        morePanel.addView(makeDivider());

        TextView moreMsg = makeMoreRow("Send Message", v -> {
            buzz(v);
            if (currentNumber != null && !currentNumber.isEmpty()) {
                try {
                    Intent sms = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(currentNumber)));
                    sms.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(sms);
                } catch (Exception ignored) {}
            }
        });
        morePanel.addView(moreMsg);
        morePanel.addView(makeDivider());

        TextView moreNote = makeMoreRow("Take Notes", v -> {
            buzz(v);
            openNotesApp();
        });
        morePanel.addView(moreNote);
        morePanel.addView(makeDivider());

        moreAudioItem = makeMoreRow("Audio Route  •  Earpiece", v -> {
            buzz(v);
            String r = WpInCallService.cycleAudioRoute();
            currentAudioRoute = "speaker".equals(r) ? CallAudioState.ROUTE_SPEAKER
                : ("bluetooth".equals(r) ? CallAudioState.ROUTE_BLUETOOTH : CallAudioState.ROUTE_EARPIECE);
            applyAudioUiState();
            updateProximityForRoute();
        });
        morePanel.addView(moreAudioItem);
        morePanel.addView(makeDivider());

        moreSwapItem = makeMoreRow("Swap Calls", v -> {
            buzz(v);
            WpInCallService.swapCalls();
        });
        moreSwapItem.setVisibility(View.GONE);
        morePanel.addView(moreSwapItem);

        moreSecondCallDiv1 = makeDivider();
        moreSecondCallDiv1.setVisibility(View.GONE);
        morePanel.addView(moreSecondCallDiv1);

        moreMergeItem = makeMoreRow("Merge Calls (Conference)", v -> {
            buzz(v);
            boolean merged = WpInCallService.mergeCalls();
            if (!merged) Toast.makeText(this, "Conference not supported on this call", Toast.LENGTH_SHORT).show();
        });
        moreMergeItem.setVisibility(View.GONE);
        morePanel.addView(moreMergeItem);

        moreSecondCallDiv2 = makeDivider();
        moreSecondCallDiv2.setVisibility(View.GONE);
        morePanel.addView(moreSecondCallDiv2);

        TextView moreAdd = makeMoreRow("Add Call", v -> {
            buzz(v);
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        });
        morePanel.addView(moreAdd);

        LinearLayout.LayoutParams mpLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        mpLp.bottomMargin = dp(18);
        mainCallView.addView(morePanel, mpLp);

        // INCOMING QUICK REPLY PILL (iOS & Android Reject with SMS)
        btnQuickReply = new TextView(this);
        btnQuickReply.setText("Reply with Message");
        btnQuickReply.setTextColor(colText);
        btnQuickReply.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btnQuickReply.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btnQuickReply.setGravity(Gravity.CENTER);
        btnQuickReply.setPadding(dp(20), dp(10), dp(20), dp(10));
        btnQuickReply.setBackground(makeNeoPillDrawable(colSurface, colRim, 99));
        btnQuickReply.setElevation(dp(3));
        btnQuickReply.setVisibility(View.GONE);
        btnQuickReply.setOnClickListener(v -> {
            buzz(v);
            openQuickReplyDialog();
        });
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        qrLp.bottomMargin = dp(24);
        mainCallView.addView(btnQuickReply, qrLp);

        // INCOMING CALL ROW (Decline Red + Accept Green)
        incomingRow = new LinearLayout(this);
        incomingRow.setOrientation(LinearLayout.HORIZONTAL);
        incomingRow.setGravity(Gravity.CENTER);
        incomingRow.setVisibility(View.GONE);
        incomingRow.setClipChildren(false);
        incomingRow.setClipToPadding(false);

        btnIncomingDecline = new NeoCircleBtn(this, NeoCircleBtn.ICON_END, NeoCircleBtn.STYLE_RED, dp(68));
        btnIncomingDecline.setOnClickListener(v -> {
            buzz(v);
            WpInCallService.endOrRejectCall();
            finish();
        });
        incomingRow.addView(wrapWithLabel(btnIncomingDecline, "Decline", 36, dp(104), null));

        btnIncomingAccept = new NeoCircleBtn(this, NeoCircleBtn.ICON_ACCEPT, NeoCircleBtn.STYLE_GREEN, dp(68));
        btnIncomingAccept.setOnClickListener(v -> {
            buzz(v);
            WpInCallService.answerCall();
        });
        incomingRow.addView(wrapWithLabel(btnIncomingAccept, "Accept", 0, dp(104), null));
        mainCallView.addView(incomingRow);

        // ACTIVE 6-ICON GRID (Audio | Video Call | Mute  /  More | End | Keypad)
        activeGridWrap = new LinearLayout(this);
        activeGridWrap.setOrientation(LinearLayout.VERTICAL);
        activeGridWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        activeGridWrap.setClipChildren(false);
        activeGridWrap.setClipToPadding(false);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER);
        row1.setClipChildren(false);
        row1.setClipToPadding(false);

        btnAudio = new NeoCircleBtn(this, NeoCircleBtn.ICON_SPEAKER, NeoCircleBtn.STYLE_NEUTRAL, dp(66));
        btnVideo = new NeoCircleBtn(this, NeoCircleBtn.ICON_VIDEO, NeoCircleBtn.STYLE_NEUTRAL, dp(66));
        btnMute = new NeoCircleBtn(this, NeoCircleBtn.ICON_MUTE, NeoCircleBtn.STYLE_NEUTRAL, dp(66));

        TextView[] audioLblHolder = new TextView[1];
        row1.addView(wrapWithLabel(btnAudio, "Audio", 4, dp(102), audioLblHolder));
        lblAudio = audioLblHolder[0];
        row1.addView(wrapWithLabel(btnVideo, "Video Call", 4, dp(102), null));
        row1.addView(wrapWithLabel(btnMute, "Mute", 0, dp(102), null));
        activeGridWrap.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER);
        row2.setClipChildren(false);
        row2.setClipToPadding(false);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        r2Lp.topMargin = dp(12);
        row2.setLayoutParams(r2Lp);

        btnMore = new NeoCircleBtn(this, NeoCircleBtn.ICON_MORE, NeoCircleBtn.STYLE_NEUTRAL, dp(66));
        btnEnd = new NeoCircleBtn(this, NeoCircleBtn.ICON_END, NeoCircleBtn.STYLE_RED, dp(66));
        btnKeypad = new NeoCircleBtn(this, NeoCircleBtn.ICON_KEYPAD, NeoCircleBtn.STYLE_NEUTRAL, dp(66));

        row2.addView(wrapWithLabel(btnMore, "More", 4, dp(102), null));
        row2.addView(wrapWithLabel(btnEnd, "End", 4, dp(102), null));
        row2.addView(wrapWithLabel(btnKeypad, "Keypad", 0, dp(102), null));
        activeGridWrap.addView(row2);

        mainCallView.addView(activeGridWrap);
        root.addView(mainCallView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        // ========== PAGE B: EXACT DIALER-MATCHING NEO-TACTILE KEYPAD ==========
        keypadView = buildFullMatchingKeypad();
        keypadView.setVisibility(View.GONE);
        keypadView.setAlpha(0f);
        root.addView(keypadView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        wireActions();
        applyDynamicThemeToAllViews();
        startAcceptPulse();
        return root;
    }

    private LinearLayout buildFullMatchingKeypad() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);
        wrap.setPadding(dp(18), dp(42), dp(18), dp(28));

        tvPadCaller = new TextView(this);
        tvPadCaller.setTextColor(colText);
        tvPadCaller.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        tvPadCaller.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tvPadCaller.setGravity(Gravity.CENTER);
        tvPadCaller.setSingleLine(true);
        wrap.addView(tvPadCaller, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        tvPadStatus = new TextView(this);
        tvPadStatus.setTextColor(colMuted);
        tvPadStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvPadStatus.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        psLp.topMargin = dp(2);
        wrap.addView(tvPadStatus, psLp);

        wrap.addView(new View(this), new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        LinearLayout readoutRow = new LinearLayout(this);
        readoutRow.setOrientation(LinearLayout.HORIZONTAL);
        readoutRow.setGravity(Gravity.CENTER_VERTICAL);
        readoutRow.setPadding(dp(12), dp(4), dp(8), dp(4));

        tvDtmfDisplay = new TextView(this);
        tvDtmfDisplay.setTextColor(colText);
        tvDtmfDisplay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        tvDtmfDisplay.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvDtmfDisplay.setLetterSpacing(0.06f);
        tvDtmfDisplay.setGravity(Gravity.CENTER);
        tvDtmfDisplay.setSingleLine(true);
        tvDtmfDisplay.setHint("Keypad");
        tvDtmfDisplay.setHintTextColor(colMuted);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        dLp.leftMargin = dp(36);
        readoutRow.addView(tvDtmfDisplay, dLp);

        NeoBackspaceBtn btnDel = new NeoBackspaceBtn(this);
        btnDel.setOnClickListener(v -> {
            buzz(v);
            if (dtmfBuffer.length() > 0) {
                dtmfBuffer.deleteCharAt(dtmfBuffer.length() - 1);
                tvDtmfDisplay.setText(dtmfBuffer.toString());
            }
        });
        btnDel.setOnLongClickListener(v -> {
            buzz(v);
            dtmfBuffer.setLength(0);
            tvDtmfDisplay.setText("");
            return true;
        });
        readoutRow.addView(btnDel, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout.LayoutParams rrLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rrLp.bottomMargin = dp(10);
        wrap.addView(readoutRow, rrLp);

        String[][][] keyData = {
            {{"1", "VM"}, {"2", "ABC"}, {"3", "DEF"}},
            {{"4", "GHI"}, {"5", "JKL"}, {"6", "MNO"}},
            {{"7", "PQRS"}, {"8", "TUV"}, {"9", "WXYZ"}},
            {{"*", ""}, {"0", "+"}, {"#", ""}}
        };

        for (int r = 0; r < keyData.length; r++) {
            LinearLayout kRow = new LinearLayout(this);
            kRow.setOrientation(LinearLayout.HORIZONTAL);
            kRow.setGravity(Gravity.CENTER);
            kRow.setClipChildren(false);
            kRow.setClipToPadding(false);

            for (int c = 0; c < 3; c++) {
                final String numTxt = keyData[r][c][0];
                final String subTxt = keyData[r][c][1];
                final char digit = numTxt.charAt(0);
                NeoKeyBtn keyBtn = new NeoKeyBtn(this, numTxt, subTxt);
                keyBtn.setOnClickListener(v -> sendDtmf(digit, v));
                LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(dp(82), dp(82));
                if (c < 2) kLp.rightMargin = dp(14);
                kRow.addView(keyBtn, kLp);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            if (r < 3) rowLp.bottomMargin = dp(4);
            wrap.addView(kRow, rowLp);
        }

        LinearLayout botRow = new LinearLayout(this);
        botRow.setOrientation(LinearLayout.HORIZONTAL);
        botRow.setGravity(Gravity.CENTER);
        botRow.setClipChildren(false);
        botRow.setClipToPadding(false);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        brLp.topMargin = dp(10);

        btnPadSpeaker = new NeoCircleBtn(this, NeoCircleBtn.ICON_SPEAKER, NeoCircleBtn.STYLE_NEUTRAL, dp(52));
        btnPadSpeaker.setOnClickListener(v -> onAudioButtonTap(v));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(dp(86), dp(86));
        spLp.rightMargin = dp(20);
        botRow.addView(btnPadSpeaker, spLp);

        btnPadEnd = new NeoCircleBtn(this, NeoCircleBtn.ICON_END, NeoCircleBtn.STYLE_RED, dp(64));
        btnPadEnd.setOnClickListener(v -> {
            buzz(v);
            WpInCallService.endOrRejectCall();
            finish();
        });
        LinearLayout.LayoutParams peLp = new LinearLayout.LayoutParams(dp(100), dp(100));
        peLp.rightMargin = dp(20);
        botRow.addView(btnPadEnd, peLp);

        btnPadHide = new NeoCircleBtn(this, NeoCircleBtn.ICON_CLOSE_DOWN, NeoCircleBtn.STYLE_NEUTRAL, dp(52));
        btnPadHide.setOnClickListener(v -> {
            buzz(v);
            toggleKeypad(false);
        });
        botRow.addView(btnPadHide, new LinearLayout.LayoutParams(dp(86), dp(86)));

        wrap.addView(botRow, brLp);
        return wrap;
    }

    private void startAcceptPulse() {
        pulseAnim = ValueAnimator.ofFloat(1f, 1.055f, 1f);
        pulseAnim.setDuration(1400L);
        pulseAnim.setRepeatCount(ValueAnimator.INFINITE);
        pulseAnim.setInterpolator(new DecelerateInterpolator());
        pulseAnim.addUpdateListener(anim -> {
            if (incomingRow.getVisibility() == View.VISIBLE && btnIncomingAccept != null) {
                float s = (float) anim.getAnimatedValue();
                btnIncomingAccept.setScaleX(s);
                btnIncomingAccept.setScaleY(s);
            }
        });
        pulseAnim.start();
    }

    private void wireActions() {
        btnAudio.setOnClickListener(v -> onAudioButtonTap(v));

        btnVideo.setOnClickListener(v -> {
            buzz(v);
            Call c = WpInCallService.currentCall;
            if (c != null && c.getVideoCall() != null) {
                try {
                    c.getVideoCall().sendSessionModifyRequest(new VideoProfile(VideoProfile.STATE_BIDIRECTIONAL));
                    Toast.makeText(this, "Requesting Video Call...", Toast.LENGTH_SHORT).show();
                    return;
                } catch (Exception ignored) {}
            }
            Toast.makeText(this, "Carrier video call not available", Toast.LENGTH_SHORT).show();
        });

        // Double-tap Caller Name -> Copy Number
        tvName.setOnClickListener(v -> {
            long now = System.currentTimeMillis();
            if (now - lastNameTapMs < 400L && currentNumber != null && !currentNumber.isEmpty()) {
                buzz(v);
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Phone", currentNumber));
                    Toast.makeText(this, "Copied " + currentFormattedNum, Toast.LENGTH_SHORT).show();
                } catch (Exception ignored) {}
                lastNameTapMs = 0L;
            } else {
                lastNameTapMs = now;
            }
        });

        btnMute.setOnClickListener(v -> {
            buzz(v);
            isMuted = WpInCallService.toggleMute();
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (WpInCallService.instance == null && am != null) {
                isMuted = !isMuted;
                am.setMicrophoneMute(isMuted);
            }
            btnMute.setActive(isMuted);
        });

        // Long-press Mute -> Direct Hold / Resume Call
        btnMute.setOnLongClickListener(v -> {
            buzz(v);
            isHeld = WpInCallService.toggleHold();
            Toast.makeText(this, isHeld ? "Call On Hold" : "Call Resumed", Toast.LENGTH_SHORT).show();
            return true;
        });

        btnMore.setOnClickListener(v -> {
            buzz(v);
            isMoreOpen = !isMoreOpen;
            if (isMoreOpen) refreshSecondCallOptions();
            morePanel.setVisibility(isMoreOpen ? View.VISIBLE : View.GONE);
            btnMore.setActive(isMoreOpen);
        });

        btnEnd.setOnClickListener(v -> {
            buzz(v);
            WpInCallService.endOrRejectCall();
            finish();
        });

        // Long-press End -> End Call & Open WhatsApp for this caller
        btnEnd.setOnLongClickListener(v -> {
            buzz(v);
            String digits = currentNumber != null ? currentNumber.replaceAll("\\D", "") : "";
            WpInCallService.endOrRejectCall();
            if (!digits.isEmpty()) {
                if (digits.length() == 10) digits = "91" + digits;
                try {
                    Intent wa = new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + digits));
                    wa.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(wa);
                } catch (Exception ignored) {}
            }
            finish();
            return true;
        });

        btnKeypad.setOnClickListener(v -> {
            buzz(v);
            toggleKeypad(true);
        });

        // Long-press Keypad -> Minimize Call to Green Status Bar Chip
        btnKeypad.setOnLongClickListener(v -> {
            buzz(v);
            moveTaskToBack(true);
            return true;
        });
    }

    private void refreshSecondCallOptions() {
        boolean hasSecond = WpInCallService.hasSecondCall();
        int vis = hasSecond ? View.VISIBLE : View.GONE;
        moreSwapItem.setVisibility(vis);
        moreSecondCallDiv1.setVisibility(vis);
        moreMergeItem.setVisibility(vis);
        moreSecondCallDiv2.setVisibility(vis);
    }

    private void onAudioButtonTap(View v) {
        buzz(v);
        if (WpInCallService.instance != null) {
            String r = WpInCallService.cycleAudioRoute();
            currentAudioRoute = "speaker".equals(r) ? CallAudioState.ROUTE_SPEAKER
                : ("bluetooth".equals(r) ? CallAudioState.ROUTE_BLUETOOTH : CallAudioState.ROUTE_EARPIECE);
        } else {
            boolean spk = (currentAudioRoute != CallAudioState.ROUTE_SPEAKER);
            currentAudioRoute = spk ? CallAudioState.ROUTE_SPEAKER : CallAudioState.ROUTE_EARPIECE;
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) am.setSpeakerphoneOn(spk);
        }
        applyAudioUiState();
        updateProximityForRoute();
    }

    private void toggleKeypad(boolean show) {
        if (isKeypadOpen == show) return;
        isKeypadOpen = show;
        if (show) {
            isMoreOpen = false;
            morePanel.setVisibility(View.GONE);
            btnMore.setActive(false);
            keypadView.setVisibility(View.VISIBLE);
            keypadView.setTranslationY(dp(24));
            keypadView.setAlpha(0f);
            keypadView.animate().alpha(1f).translationY(0f).setDuration(220L)
                .setInterpolator(new DecelerateInterpolator()).start();
            mainCallView.animate().alpha(0f).setDuration(140L)
                .withEndAction(() -> {
                    if (isKeypadOpen) mainCallView.setVisibility(View.GONE);
                }).start();
        } else {
            mainCallView.setVisibility(View.VISIBLE);
            mainCallView.setAlpha(0f);
            mainCallView.animate().alpha(1f).setDuration(200L).start();
            keypadView.animate().alpha(0f).translationY(dp(20)).setDuration(160L)
                .withEndAction(() -> {
                    if (!isKeypadOpen) keypadView.setVisibility(View.GONE);
                }).start();
        }
        btnKeypad.setActive(show);
    }

    private void sendDtmf(char digit, View v) {
        buzz(v);
        dtmfBuffer.append(digit);
        tvDtmfDisplay.setText(dtmfBuffer.toString());
        Call c = WpInCallService.currentCall;
        if (c != null) {
            try {
                c.playDtmfTone(digit);
                mainHandler.postDelayed(() -> {
                    try { c.stopDtmfTone(); } catch (Exception ignored) {}
                }, 150L);
            } catch (Exception ignored) {}
        }
    }

    private void buzz(View v) {
        if (hapticEnabled && v != null) {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        }
    }

    private LinearLayout wrapWithLabel(View btn, String label, int rightMarginDp, int boxSizePx, TextView[] outLbl) {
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

        wrap.addView(btn, new LinearLayout.LayoutParams(boxSizePx, boxSizePx));

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(colMuted);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        lbl.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lLp.topMargin = -dp(8);
        wrap.addView(lbl, lLp);
        if (outLbl != null && outLbl.length > 0) outLbl[0] = lbl;
        return wrap;
    }

    private TextView makeMoreRow(String text, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(uiMode == 4 ? Color.WHITE : colText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setPadding(dp(4), dp(12), dp(4), dp(12));
        tv.setOnClickListener(click);
        moreRowsList.add(tv);
        return tv;
    }

    private View makeDivider() {
        View v = new View(this);
        v.setBackgroundColor(uiMode == 4 ? Color.argb(65, 255, 255, 255) : colHairline);
        v.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        moreDivsList.add(v);
        return v;
    }

    private static BitmapShader getGrainShader() {
        if (cachedGrainShader == null) {
            int s = 48;
            Bitmap bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            int seed = 108108;
            int[] pixels = new int[s * s];
            for (int i = 0; i < pixels.length; i++) {
                seed = (seed * 1103515245 + 12345) & 0x7fffffff;
                int bucket = (seed >> 16) & 7;
                if (bucket == 0) pixels[i] = Color.argb(22, 255, 255, 255);
                else if (bucket == 1) pixels[i] = Color.argb(12, 255, 255, 255);
                else if (bucket == 2) pixels[i] = Color.argb(20, 0, 0, 0);
                else if (bucket == 3) pixels[i] = Color.argb(11, 0, 0, 0);
                else pixels[i] = Color.TRANSPARENT;
            }
            bmp.setPixels(pixels, 0, s, 0, 0, s, s);
            cachedGrainShader = new BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        }
        return cachedGrainShader;
    }

    private Drawable makeModePillDrawable(int fallbackFill, int fallbackStroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(radiusDp));
        switch (uiMode) {
            case 0: // 3D Glass
                d.setOrientation(GradientDrawable.Orientation.TL_BR);
                d.setColors(new int[]{
                    Color.argb(isLightSurface ? 128 : 80, 255, 255, 255),
                    Color.argb(isLightSurface ? 46 : 26, 255, 255, 255),
                    Color.argb(isLightSurface ? 82 : 48, 255, 255, 255)
                });
                d.setStroke(dp(1), Color.argb(isLightSurface ? 155 : 105, 255, 255, 255));
                break;
            case 2: // Drop Shadow
                d.setColor(colSurfaceElev);
                d.setStroke(dp(1), colHairline);
                break;
            case 3: // Glow Effect (Warm Amber)
                d.setColor(colSurface);
                d.setStroke(Math.max(1, Math.round(dpf(1.5f))), Color.argb(232, 255, 196, 98));
                break;
            case 4: // Gradient Overlay
                d.setOrientation(GradientDrawable.Orientation.TL_BR);
                d.setColors(new int[]{
                    Color.parseColor("#7C5CE6"),
                    Color.parseColor("#C850C0"),
                    Color.parseColor("#FF9A62")
                });
                d.setStroke(dp(1), Color.argb(95, 255, 255, 255));
                break;
            case 5: // Outer Glow (Cool Blue)
                d.setColor(colSurfaceElev);
                d.setStroke(Math.max(1, Math.round(dpf(1.5f))), Color.argb(228, 96, 165, 250));
                break;
            case 6: // Inner Shadow
                d.setColor(colInset);
                d.setStroke(dp(1), colShadowDark);
                break;
            case 7: // Bevel & Emboss
                d.setOrientation(GradientDrawable.Orientation.TL_BR);
                d.setColors(new int[]{colSurfaceElev, colSurface, colInset});
                d.setStroke(Math.max(1, Math.round(dpf(1.4f))), colRim);
                break;
            case 8: // Satin
                d.setOrientation(GradientDrawable.Orientation.TL_BR);
                d.setColors(new int[]{colInset, colSurfaceElev, colSurface, colSurfaceElev, colInset});
                d.setStroke(dp(1), colRim);
                break;
            case 9: // Texture Overlay
                return new TexturePillDrawable(dpf(radiusDp));
            default: // Neumorphism (1)
                d.setColor(fallbackFill);
                d.setStroke(dp(1), fallbackStroke);
                break;
        }
        return d;
    }

    private Drawable makeNeoPillDrawable(int fill, int stroke, int radiusDp) {
        return makeModePillDrawable(fill, stroke, radiusDp);
    }

    private class TexturePillDrawable extends Drawable {
        private final float radiusPx;
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint grainP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();

        TexturePillDrawable(float radiusPx) {
            this.radiusPx = radiusPx;
            grainP.setShader(getGrainShader());
            rimP.setStyle(Paint.Style.STROKE);
            rimP.setStrokeWidth(dpf(1));
        }

        @Override
        public void draw(Canvas c) {
            float ins = dpf(0.5f);
            rf.set(ins, ins, getBounds().width() - ins, getBounds().height() - ins);
            if (rf.width() <= 0 || rf.height() <= 0) return;
            fillP.setColor(colSurface);
            c.drawRoundRect(rf, radiusPx, radiusPx, fillP);
            c.drawRoundRect(rf, radiusPx, radiusPx, grainP);
            rimP.setColor(colHairline);
            c.drawRoundRect(rf, radiusPx, radiusPx, rimP);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private void applyDynamicThemeToAllViews() {
        lastAppliedThemeHash = (uiMode * 31) ^ colBg ^ colAccent ^ (hapticEnabled ? 1 : 0);
        setupWindow();
        if (rootBgDrawable != null) rootBgDrawable.invalidateSelf();
        if (rootView != null) rootView.invalidate();

        boolean isGrad = (uiMode == 4);
        boolean vfOn = WpInCallService.isVoiceFocusOn;
        float elev = (uiMode == 6 || uiMode == 0) ? 0f : (uiMode == 2 ? dp(5) : dp(3));

        if (tvVoiceFocus != null) {
            tvVoiceFocus.setBackground(makeModePillDrawable(colSurface, colRim, 99));
            tvVoiceFocus.setTextColor(isGrad ? Color.WHITE : (vfOn ? colAccent : colMuted));
            tvVoiceFocus.setElevation(elev);
        }
        if (tvStatus != null) {
            tvStatus.setBackground(makeModePillDrawable(colSurface, colRim, 99));
            tvStatus.setTextColor(isGrad ? Color.WHITE : colMuted);
            tvStatus.setElevation(elev);
        }
        if (tvSecondCallPill != null) {
            tvSecondCallPill.setBackground(makeModePillDrawable(colSurface, colRim, 99));
            tvSecondCallPill.setTextColor(isGrad ? Color.WHITE : colAccent);
            tvSecondCallPill.setElevation(elev);
        }
        if (btnQuickReply != null) {
            btnQuickReply.setBackground(makeModePillDrawable(colSurface, colRim, 99));
            btnQuickReply.setTextColor(isGrad ? Color.WHITE : colText);
            btnQuickReply.setElevation(elev);
        }
        if (tvName != null) tvName.setTextColor(colText);
        if (tvNumber != null) tvNumber.setTextColor(colMuted);
        if (tvPadCaller != null) tvPadCaller.setTextColor(colText);
        if (tvPadStatus != null) tvPadStatus.setTextColor(colMuted);
        if (tvDtmfDisplay != null) {
            tvDtmfDisplay.setTextColor(colText);
            tvDtmfDisplay.setHintTextColor(colMuted);
        }

        for (TextView tv : moreRowsList) {
            if (tv == moreHoldItem && isHeld) {
                tv.setTextColor(isGrad ? Color.parseColor("#FFE4E6") : COL_RED);
            } else if (tv == moreRecordItem && isRecording) {
                tv.setTextColor(isGrad ? Color.parseColor("#FFE4E6") : COL_RED);
            } else {
                tv.setTextColor(isGrad ? Color.WHITE : colText);
            }
        }
        int divCol = isGrad ? Color.argb(65, 255, 255, 255) : colHairline;
        for (View div : moreDivsList) {
            div.setBackgroundColor(divCol);
        }
        for (View v : themedViewsList) {
            if (v instanceof NeoCardView) ((NeoCardView) v).refreshShaders();
            else if (v instanceof NeoKeyBtn) ((NeoKeyBtn) v).refreshShaders();
            else if (v instanceof NeoCircleBtn) ((NeoCircleBtn) v).refreshShaders();
            v.invalidate();
        }
    }

    // ===== AMBIENT MODE-AWARE BACKGROUND DRAWABLE (Matches index.html's 10 modes!) =====
    private class AmbientBgDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int lastW = -1, lastH = -1, lastHash = 0;
        private LinearGradient baseGrad;
        private RadialGradient g1, g2, g3, g4;

        private void ensureShaders(int w, int h) {
            int hash = (uiMode * 31) ^ colBg ^ colBgLight ^ colBgBot;
            if (w == lastW && h == lastH && hash == lastHash && baseGrad != null) return;
            lastW = w; lastH = h; lastHash = hash;
            baseGrad = new LinearGradient(w, 0, 0, h, new int[]{colBgLight, colBg, colBgBot}, null, Shader.TileMode.CLAMP);
            g1 = g2 = g3 = g4 = null;
            if (uiMode == 0) { // 3D Glass colorful ambient blobs
                g1 = new RadialGradient(w * 0.14f, h * 0.12f, Math.max(w, h) * 0.56f, Color.argb(96, 56, 189, 248), Color.TRANSPARENT, Shader.TileMode.CLAMP);
                g2 = new RadialGradient(w * 0.88f, h * 0.22f, Math.max(w, h) * 0.54f, Color.argb(90, 168, 85, 247), Color.TRANSPARENT, Shader.TileMode.CLAMP);
                g3 = new RadialGradient(w * 0.78f, h * 0.86f, Math.max(w, h) * 0.56f, Color.argb(80, 251, 146, 60), Color.TRANSPARENT, Shader.TileMode.CLAMP);
                g4 = new RadialGradient(w * 0.18f, h * 0.84f, Math.max(w, h) * 0.52f, Color.argb(70, 236, 72, 153), Color.TRANSPARENT, Shader.TileMode.CLAMP);
            } else if (uiMode == 3) { // Warm Glow aura
                g1 = new RadialGradient(w * 0.50f, h * 0.10f, Math.max(w, h) * 0.55f, Color.argb(54, 251, 191, 36), Color.TRANSPARENT, Shader.TileMode.CLAMP);
                g2 = new RadialGradient(w * 0.85f, h * 0.88f, Math.max(w, h) * 0.52f, Color.argb(52, 251, 146, 60), Color.TRANSPARENT, Shader.TileMode.CLAMP);
            } else if (uiMode == 5) { // Cool Outer Glow aura
                g1 = new RadialGradient(w * 0.20f, h * 0.15f, Math.max(w, h) * 0.55f, Color.argb(58, 96, 165, 250), Color.TRANSPARENT, Shader.TileMode.CLAMP);
                g2 = new RadialGradient(w * 0.80f, h * 0.85f, Math.max(w, h) * 0.52f, Color.argb(52, 56, 189, 248), Color.TRANSPARENT, Shader.TileMode.CLAMP);
            }
        }

        @Override
        public void draw(Canvas c) {
            int w = getBounds().width();
            int h = getBounds().height();
            if (w <= 0 || h <= 0) return;
            ensureShaders(w, h);
            paint.setShader(baseGrad);
            c.drawRect(0, 0, w, h, paint);
            if (g1 != null) { paint.setShader(g1); c.drawRect(0, 0, w, h, paint); }
            if (g2 != null) { paint.setShader(g2); c.drawRect(0, 0, w, h, paint); }
            if (g3 != null) { paint.setShader(g3); c.drawRect(0, 0, w, h, paint); }
            if (g4 != null) { paint.setShader(g4); c.drawRect(0, 0, w, h, paint); }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    private String readTelecomContactName(Call.Details details) {
        if (details == null) return null;
        try {
            Method m = Call.Details.class.getMethod("getContactDisplayName");
            Object val = m.invoke(details);
            if (val instanceof String && !((String) val).trim().isEmpty()) {
                return ((String) val).trim();
            }
        } catch (Exception ignored) {}
        String display = details.getCallerDisplayName();
        return (display != null && !display.trim().isEmpty()) ? display.trim() : null;
    }

    private String readPendingDialedName(String targetKey) {
        if (targetKey == null || targetKey.isEmpty()) return null;
        try {
            SharedPreferences sp = getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
            long ts = sp.getLong("last_dialed_ts", 0L);
            if (System.currentTimeMillis() - ts > 45_000L) return null;
            String num = sp.getString("last_dialed_num", "");
            String name = sp.getString("last_dialed_name", "");
            if (targetKey.equals(lastTenDigits(num)) && isRealName(name, num)) {
                return name.trim();
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void bindCall(Call call) {
        Call.Details details = call.getDetails();
        String rawNum = (details != null && details.getHandle() != null)
            ? normalizePhone(details.getHandle().getSchemeSpecificPart())
            : currentNumber;
        String telecomName = readTelecomContactName(details);
        int state = call.getState();

        isHeld = (state == Call.STATE_HOLDING);
        if (moreHoldItem != null) {
            moreHoldItem.setText(isHeld ? "Resume Call  •  On Hold" : "Hold Call");
            moreHoldItem.setTextColor(isHeld ? (uiMode == 4 ? Color.parseColor("#FFE4E6") : COL_RED) : (uiMode == 4 ? Color.WHITE : colText));
        }
        if (isMoreOpen) refreshSecondCallOptions();

        String status;
        String secondLbl = WpInCallService.getSecondaryCallLabel();
        if (tvSecondCallPill != null) {
            if (secondLbl != null) {
                tvSecondCallPill.setText(secondLbl + "  •  Swap");
                tvSecondCallPill.setVisibility(View.VISIBLE);
            } else {
                tvSecondCallPill.setVisibility(View.GONE);
            }
        }

        if (state == Call.STATE_RINGING) {
            incomingRow.setVisibility(View.VISIBLE);
            if (btnQuickReply != null) btnQuickReply.setVisibility(View.VISIBLE);
            activeGridWrap.setVisibility(View.GONE);
            morePanel.setVisibility(View.GONE);
            if (isKeypadOpen) toggleKeypad(false);
            status = "Incoming Call";
        } else if (state == Call.STATE_ACTIVE) {
            incomingRow.setVisibility(View.GONE);
            if (btnQuickReply != null) btnQuickReply.setVisibility(View.GONE);
            activeGridWrap.setVisibility(View.VISIBLE);
            if (callStartMs == 0L) callStartMs = System.currentTimeMillis();
            if (!autoRecordTriggered && !isRecording) {
                autoRecordTriggered = true;
                SharedPreferences spRec = getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
                if (spRec.getBoolean("auto_record", false) && hasRecordAudioPermission()) {
                    toggleCallRecording();
                }
            }
            long sec = Math.max(0L, (System.currentTimeMillis() - callStartMs) / 1000L);
            status = String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L);
        } else if (state == Call.STATE_DISCONNECTED) {
            finish();
            return;
        } else {
            incomingRow.setVisibility(View.GONE);
            if (btnQuickReply != null) btnQuickReply.setVisibility(View.GONE);
            activeGridWrap.setVisibility(View.VISIBLE);
            status = (state == Call.STATE_HOLDING) ? "On Hold" : "Calling...";
        }

        if (WpInCallService.isConference(call)) {
            updateIdentityUi("", "Conference Call", status);
            return;
        }

        // Resolve contact name cleanly without timer ticks overwriting it!
        String key = lastTenDigits(rawNum);
        if (!key.isEmpty() && !key.equals(resolvedForKey)) {
            resolvedForKey = "";
            resolvedName = "";
            String pending = readPendingDialedName(key);
            if (isRealName(telecomName, rawNum)) {
                resolvedForKey = key;
                resolvedName = telecomName;
            } else if (pending != null) {
                resolvedForKey = key;
                resolvedName = pending;
            }
            if (!key.equals(lookupInFlightKey)) {
                lookupContactNameAsync(rawNum, key);
            }
        } else if (!key.isEmpty() && resolvedName.isEmpty()) {
            String pending = readPendingDialedName(key);
            if (isRealName(telecomName, rawNum)) {
                resolvedForKey = key;
                resolvedName = telecomName;
            } else if (pending != null) {
                resolvedForKey = key;
                resolvedName = pending;
            }
        }

        String displayName = "";
        if (key.equals(resolvedForKey) && !resolvedName.isEmpty()) {
            displayName = resolvedName;
        } else if (isRealName(telecomName, rawNum)) {
            displayName = telecomName;
        }
        updateIdentityUi(rawNum, displayName, status);
    }

    private void updateIdentityUi(String rawNum, String name, String status) {
        currentNumber = rawNum != null ? rawNum : "";
        currentFormattedNum = formatIndianNumber(currentNumber);
        currentDisplayName = (name != null && !name.trim().isEmpty())
            ? name.trim()
            : (!currentFormattedNum.isEmpty() ? currentFormattedNum : "Unknown");
        currentStatusText = status;

        if (!currentDisplayName.equals(tvName.getText().toString())) tvName.setText(currentDisplayName);
        String subNum = currentDisplayName.equals(currentFormattedNum) ? "" : currentFormattedNum;
        if (!subNum.equals(tvNumber.getText().toString())) tvNumber.setText(subNum);
        if (!status.equals(tvStatus.getText().toString())) tvStatus.setText(status);

        if (tvPadCaller != null) tvPadCaller.setText(currentDisplayName);
        if (tvPadStatus != null) tvPadStatus.setText(status);
    }

    private boolean isRealName(String candidate, String rawNum) {
        if (candidate == null) return false;
        String c = candidate.trim();
        if (c.isEmpty()) return false;
        String cDigits = c.replaceAll("\\D", "");
        String rDigits = rawNum != null ? rawNum.replaceAll("\\D", "") : "";
        if (!cDigits.isEmpty() && (cDigits.equals(rDigits) || c.replaceAll("[\\s\\-+()]", "").equals(cDigits))) {
            return false;
        }
        return true;
    }

    private String normalizePhone(String raw) {
        if (raw == null) return "";
        String decoded = raw;
        try { decoded = Uri.decode(raw); } catch (Exception ignored) {}
        return decoded.trim().replaceAll("[\\s\\-()]", "");
    }

    private String lastTenDigits(String raw) {
        if (raw == null) return "";
        String digits = raw.replaceAll("\\D", "");
        return digits.length() > 10 ? digits.substring(digits.length() - 10) : digits;
    }

    private String formatIndianNumber(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("\\s+", "");
        if (s.matches("^\\d{10}$")) return s.substring(0, 5) + " " + s.substring(5);
        if (s.matches("^\\+91\\d{10}$")) return "+91 " + s.substring(3, 8) + " " + s.substring(8);
        return raw;
    }

    private void lookupContactNameAsync(String phone, String key) {
        if (phone == null || phone.isEmpty() || key.isEmpty()) return;
        lookupInFlightKey = key;
        if (ioPool.isShutdown()) return;
        ioPool.execute(() -> {
            String found = queryPhoneLookup(phone);
            if (found == null && key.length() == 10) found = queryPhoneLookup(key);
            if (found == null && key.length() == 10) found = queryPhoneLookup("+91" + key);
            if (found == null && key.length() >= 7) found = queryBySuffix(key);

            final String finalFound = found;
            mainHandler.post(() -> {
                if (key.equals(lookupInFlightKey)) lookupInFlightKey = "";
                if (finalFound != null && !finalFound.trim().isEmpty()) {
                    resolvedForKey = key;
                    resolvedName = finalFound.trim();
                    if (key.equals(lastTenDigits(currentNumber))) {
                        updateIdentityUi(currentNumber, resolvedName, currentStatusText);
                    }
                }
            });
        });
    }

    private String queryPhoneLookup(String number) {
        try {
            Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
            try (Cursor c = getContentResolver().query(uri, new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    String name = c.getString(0);
                    if (name != null && !name.trim().isEmpty()) return name.trim();
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private String queryBySuffix(String targetLast10) {
        try {
            String tail = targetLast10.length() > 7 ? targetLast10.substring(targetLast10.length() - 7) : targetLast10;
            try (Cursor c = getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER},
                ContactsContract.CommonDataKinds.Phone.NUMBER + " LIKE ?",
                new String[]{"%" + tail + "%"},
                null
            )) {
                if (c != null) {
                    while (c.moveToNext()) {
                        String name = c.getString(0);
                        String num = c.getString(1);
                        if (targetLast10.equals(lastTenDigits(num)) && name != null && !name.trim().isEmpty()) {
                            return name.trim();
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void openQuickReplyDialog() {
        SharedPreferences sp = getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
        String raw = sp.getString("quick_replies", "Call you back shortly|Busy right now|In a meeting, will call later|On my way");
        String[] items = (raw != null && !raw.trim().isEmpty())
            ? raw.split("\\|")
            : new String[]{"Call you back shortly", "Busy right now", "In a meeting", "On my way"};
        try {
            new AlertDialog.Builder(this)
                .setTitle("Reject with Message")
                .setItems(items, (dialog, which) -> {
                    String msg = items[which].trim();
                    WpInCallService.rejectWithMessage(msg);
                    Toast.makeText(this, "Sent: " + msg, Toast.LENGTH_SHORT).show();
                    finish();
                })
                .setNegativeButton("Cancel", null)
                .show();
        } catch (Exception ignored) {}
    }

    private void openNotesApp() {
        // Priority 1: Future custom notes app (com.suraj.wpnotes)
        // Priority 2: Samsung Notes (com.samsung.android.app.notes) in Pop-up / Multi-window style
        // Priority 3: Built-in Quick Call Note fallback
        String[] pkgs = new String[]{"com.suraj.wpnotes", "com.samsung.android.app.notes"};
        for (String pkg : pkgs) {
            try {
                Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
                    launch.putExtra(Intent.EXTRA_SUBJECT, "Call with " + currentDisplayName);
                    startActivity(launch);
                    return;
                }
            } catch (Exception ignored) {}
        }
        openQuickNoteDialog();
    }

    private void openViewContact() {
        if (currentNumber == null || currentNumber.isEmpty()) {
            Toast.makeText(this, "No contact number", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Uri lookupUri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(currentNumber));
            try (Cursor c = getContentResolver().query(lookupUri, new String[]{ContactsContract.PhoneLookup._ID, ContactsContract.PhoneLookup.LOOKUP_KEY}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    long id = c.getLong(0);
                    String key = c.getString(1);
                    Uri contactUri = ContactsContract.Contacts.getLookupUri(id, key);
                    Intent viewIntent = new Intent(Intent.ACTION_VIEW, contactUri);
                    viewIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(viewIntent);
                    return;
                }
            }
            Intent addIntent = new Intent(ContactsContract.Intents.Insert.ACTION);
            addIntent.setType(ContactsContract.RawContacts.CONTENT_TYPE);
            addIntent.putExtra(ContactsContract.Intents.Insert.PHONE, currentNumber);
            addIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(addIntent);
        } catch (Exception e) {
            Toast.makeText(this, "Could not open contact", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean hasRecordAudioPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 3091 && grantResults != null && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            toggleCallRecording();
        }
    }

    private void toggleCallRecording() {
        if (isRecording) {
            stopCallRecording();
            Toast.makeText(this, "Recording saved", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!hasRecordAudioPermission()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 3091);
                Toast.makeText(this, "Allow Microphone permission to record", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        try {
            File dir = new File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "CallRecordings");
            if (!dir.exists()) dir.mkdirs();
            String safeName = currentDisplayName.replaceAll("[^a-zA-Z0-9_-]", "_");
            File outFile = new File(dir, safeName + "_" + System.currentTimeMillis() + ".m4a");

            mediaRecorder = new MediaRecorder();
            try {
                mediaRecorder.setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION);
            } catch (Exception e) {
                mediaRecorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            }
            mediaRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            mediaRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            mediaRecorder.setAudioEncodingBitRate(96000);
            mediaRecorder.setAudioSamplingRate(44100);
            mediaRecorder.setOutputFile(outFile.getAbsolutePath());
            mediaRecorder.prepare();
            mediaRecorder.start();
            isRecording = true;
            if (moreRecordItem != null) {
                moreRecordItem.setText("Stop Recording  •  REC");
                moreRecordItem.setTextColor(uiMode == 4 ? Color.parseColor("#FFE4E6") : COL_RED);
            }
            Toast.makeText(this, "Recording started", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            stopCallRecording();
            Toast.makeText(this, "Recording permission needed or blocked by OS", Toast.LENGTH_SHORT).show();
        }
    }

    private void stopCallRecording() {
        if (mediaRecorder != null) {
            try { mediaRecorder.stop(); } catch (Exception ignored) {}
            try { mediaRecorder.release(); } catch (Exception ignored) {}
            mediaRecorder = null;
        }
        isRecording = false;
        if (moreRecordItem != null) {
            moreRecordItem.setText("Record Call");
            moreRecordItem.setTextColor(uiMode == 4 ? Color.WHITE : colText);
        }
    }

    private void openQuickNoteDialog() {
        try {
            final EditText input = new EditText(this);
            input.setHint("Write note for " + currentDisplayName + "...");
            input.setPadding(dp(20), dp(14), dp(20), dp(14));
            new AlertDialog.Builder(this)
                .setTitle("Quick Call Note")
                .setView(input)
                .setPositiveButton("Save", (dialog, which) -> {
                    String txt = input.getText() != null ? input.getText().toString().trim() : "";
                    if (txt.isEmpty()) return;
                    saveInCallNote(currentNumber, currentDisplayName, txt);
                    Toast.makeText(this, "Note saved to contact", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
        } catch (Exception ignored) {}
    }

    private void saveInCallNote(String num, String name, String note) {
        try {
            SharedPreferences sp = getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
            String existing = sp.getString("incall_notes_json", "[]");
            JSONArray arr = new JSONArray(existing != null && !existing.isEmpty() ? existing : "[]");
            JSONObject obj = new JSONObject();
            obj.put("number", num != null ? num : "");
            obj.put("name", name != null ? name : "");
            obj.put("note", note);
            obj.put("ts", System.currentTimeMillis());
            arr.put(obj);
            sp.edit().putString("incall_notes_json", arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private float dpf(float v) { return v * getResources().getDisplayMetrics().density; }

    // ===== 1. MODE-AWARE CONTROL CARD (All 10 Graphic Effects + Cached Shaders + Crisp Glass/InnerShadow) =====
    private class NeoCardView extends LinearLayout {
        private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pAlt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF innerRect = new RectF();
        private final Path clipPath = new Path();
        private LinearGradient cachedGrad = null;
        private int lastW = -1, lastH = -1, lastHash = 0;

        NeoCardView(Context ctx) {
            super(ctx);
            setWillNotDraw(false);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            themedViewsList.add(this);
        }

        void refreshShaders() {
            lastHash = 0;
            cachedGrad = null;
            invalidate();
        }

        private void ensureShader(float r) {
            int w = getWidth(), h = getHeight();
            int hash = (uiMode * 31) ^ colSurface ^ colInset ^ colSurfaceElev;
            if (w == lastW && h == lastH && hash == lastHash && cachedGrad != null) return;
            lastW = w; lastH = h; lastHash = hash;
            float pad = dpf(12);
            rect.set(pad, pad, w - pad, h - pad);
            float outset = dpf(4.5f);
            innerRect.set(rect.left - outset, rect.top - outset, rect.right + outset, rect.bottom + outset);
            clipPath.reset();
            clipPath.addRoundRect(rect, r, r, Path.Direction.CW);
            if (uiMode == 0) {
                cachedGrad = new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                    new int[]{Color.argb(isLightSurface ? 128 : 80, 255, 255, 255), Color.argb(isLightSurface ? 32 : 20, 255, 255, 255), Color.argb(isLightSurface ? 84 : 52, 255, 255, 255)},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP);
            } else if (uiMode == 4) {
                cachedGrad = new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                    new int[]{Color.parseColor("#7C5CE6"), Color.parseColor("#C850C0"), Color.parseColor("#FF9A62")},
                    null, Shader.TileMode.CLAMP);
            } else if (uiMode == 7) {
                cachedGrad = new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                    new int[]{colSurfaceElev, colSurface, colInset}, null, Shader.TileMode.CLAMP);
            } else if (uiMode == 8) {
                cachedGrad = new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                    new int[]{colInset, colSurfaceElev, colSurface, colSurfaceElev, colInset},
                    new float[]{0f, 0.24f, 0.50f, 0.76f, 1f}, Shader.TileMode.CLAMP);
            } else {
                cachedGrad = new LinearGradient(rect.right, rect.top, rect.left, rect.bottom,
                    colSurfaceElev, colSurface, Shader.TileMode.CLAMP);
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float r = dpf(24);
            ensureShader(r);

            pFill.setStyle(Paint.Style.FILL);
            pFill.setShader(null);
            pFill.setShadowLayer(0, 0, 0, Color.TRANSPARENT);
            pAlt.setStyle(Paint.Style.FILL);
            pAlt.setShader(null);
            pAlt.setShadowLayer(0, 0, 0, Color.TRANSPARENT);
            pRim.setStyle(Paint.Style.STROKE);
            pRim.setStrokeWidth(dpf(1.2f));
            pRim.setShadowLayer(0, 0, 0, Color.TRANSPARENT);

            switch (uiMode) {
                case 0: // Crystal-Clear 3D Glass (outer rim shadow only -> never muddy grey center!)
                    pAlt.setStyle(Paint.Style.STROKE);
                    pAlt.setStrokeWidth(dpf(2.4f));
                    pAlt.setColor(Color.argb(isLightSurface ? 45 : 70, 255, 255, 255));
                    pAlt.setShadowLayer(dpf(9), 0, dpf(4.5f), Color.argb(38, 0, 0, 0));
                    c.drawRoundRect(rect, r, r, pAlt);
                    pFill.setShader(cachedGrad);
                    c.drawRoundRect(rect, r, r, pFill);
                    pRim.setColor(Color.argb(isLightSurface ? 165 : 115, 255, 255, 255));
                    c.drawRoundRect(rect, r, r, pRim);
                    break;
                case 2: // Drop Shadow
                    pFill.setColor(colSurfaceElev);
                    pFill.setShadowLayer(dpf(10), 0, dpf(6), Color.argb(58, 15, 23, 42));
                    c.drawRoundRect(rect, r, r, pFill);
                    pRim.setColor(colHairline);
                    c.drawRoundRect(rect, r, r, pRim);
                    break;
                case 3: // Glow Effect (Warm Amber)
                    pFill.setColor(colSurface);
                    pFill.setShadowLayer(dpf(10), 0, 0, Color.argb(118, 255, 174, 62));
                    c.drawRoundRect(rect, r, r, pFill);
                    pRim.setStrokeWidth(dpf(1.6f));
                    pRim.setColor(Color.argb(232, 255, 196, 98));
                    c.drawRoundRect(rect, r, r, pRim);
                    break;
                case 4: // Gradient Overlay
                    pFill.setShader(cachedGrad);
                    pFill.setShadowLayer(dpf(10), 0, dpf(5), Color.argb(82, 124, 92, 230));
                    c.drawRoundRect(rect, r, r, pFill);
                    pRim.setColor(Color.argb(95, 255, 255, 255));
                    c.drawRoundRect(rect, r, r, pRim);
                    break;
                case 5: // Outer Glow (Cool Blue)
                    pFill.setColor(colSurfaceElev);
                    pFill.setShadowLayer(dpf(10), 0, 0, Color.argb(128, 96, 165, 250));
                    c.drawRoundRect(rect, r, r, pFill);
                    pRim.setStrokeWidth(dpf(1.6f));
                    pRim.setColor(Color.argb(238, 255, 255, 255));
                    c.drawRoundRect(rect, r, r, pRim);
                    break;
                case 6: // Silky Debossed Inner Shadow (outset stroke clipped -> zero hard dark edge!)
                    pFill.setColor(colSurface);
                    c.drawRoundRect(rect, r, r, pFill);
                    c.save();
                    c.clipPath(clipPath);
                    pAlt.setStyle(Paint.Style.STROKE);
                    pAlt.setStrokeWidth(dpf(9));
                    pAlt.setColor(Color.TRANSPARENT);
                    pAlt.setShadowLayer(dpf(7), dpf(4.5f), dpf(4.5f), colShadowDark);
                    c.drawRoundRect(innerRect, r + dpf(4.5f), r + dpf(4.5f), pAlt);
                    pAlt.setShadowLayer(dpf(6), -dpf(3.5f), -dpf(3.5f), colShadowLight);
                    c.drawRoundRect(innerRect, r + dpf(4.5f), r + dpf(4.5f), pAlt);
                    c.restore();
                    pRim.setColor(colHairline);
                    c.drawRoundRect(rect, r, r, pRim);
                    break;
                case 7: // Bevel & Emboss (3D raised hardware edge)
                    pFill.setShader(cachedGrad);
                    pFill.setShadowLayer(dpf(9), 0, dpf(5), Color.argb(56, 15, 23, 42));
                    c.drawRoundRect(rect, r, r, pFill);
                    pRim.setStrokeWidth(dpf(2.0f));
                    pRim.setColor(colRim);
                    c.drawRoundRect(rect, r, r, pRim);
                    pAlt.setStyle(Paint.Style.STROKE);
                    pAlt.setStrokeWidth(dpf(3.2f));
                    pAlt.setColor(colShadowDark);
                    c.drawLine(rect.left + r * 0.7f, rect.bottom, rect.right - r * 0.7f, rect.bottom, pAlt);
                    break;
                case 8: // Satin Effect
                    pFill.setShader(cachedGrad);
                    pFill.setShadowLayer(dpf(9), 0, dpf(4), colShadowDark);
                    c.drawRoundRect(rect, r, r, pFill);
                    pRim.setColor(colRim);
                    c.drawRoundRect(rect, r, r, pRim);
                    break;
                case 9: // Texture Overlay (Cached Paper Grain BitmapShader)
                    pFill.setColor(colSurface);
                    pFill.setShadowLayer(dpf(9), 0, dpf(4), colShadowDark);
                    c.drawRoundRect(rect, r, r, pFill);
                    pAlt.setShader(getGrainShader());
                    c.drawRoundRect(rect, r, r, pAlt);
                    pRim.setColor(colHairline);
                    c.drawRoundRect(rect, r, r, pRim);
                    break;
                default: // Neumorphism (1)
                    pAlt.setColor(colSurface);
                    pAlt.setShadowLayer(dpf(9), dpf(4), -dpf(4), colShadowLight);
                    c.drawRoundRect(rect, r, r, pAlt);
                    pFill.setShader(cachedGrad);
                    pFill.setShadowLayer(dpf(10), -dpf(4), dpf(6), colShadowDark);
                    c.drawRoundRect(rect, r, r, pFill);
                    pRim.setColor(colRim);
                    c.drawRoundRect(rect, r, r, pRim);
                    break;
            }
            super.onDraw(c);
        }
    }

    // ===== 2. MODE-AWARE DIALER KEY (All 10 Graphic Effects + Cached Shaders) =====
    private class NeoKeyBtn extends View {
        private final String numText, subText;
        private boolean pressed = false;
        private LinearGradient cachedGrad = null;
        private int lastW = -1, lastH = -1, lastHash = 0;

        private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pAlt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint numPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clipPath = new Path();

        NeoKeyBtn(Context ctx, String numText, String subText) {
            super(ctx);
            this.numText = numText;
            this.subText = subText != null ? subText : "";
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            setClickable(true);
            themedViewsList.add(this);

            numPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 27, getResources().getDisplayMetrics()));
            numPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            numPaint.setTextAlign(Paint.Align.CENTER);

            subPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9, getResources().getDisplayMetrics()));
            subPaint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            subPaint.setLetterSpacing(0.12f);
            subPaint.setTextAlign(Paint.Align.CENTER);
            refreshShaders();
        }

        void refreshShaders() {
            lastHash = 0;
            cachedGrad = null;
            numPaint.setColor(uiMode == 4 ? Color.WHITE : colText);
            subPaint.setColor(uiMode == 4 ? Color.argb(220, 255, 255, 255) : colMuted);
            invalidate();
        }

        private void ensureShader(float cx, float cy, float rad) {
            int w = getWidth(), h = getHeight();
            int hash = (uiMode * 31) ^ colSurface ^ colInset ^ colSurfaceElev;
            if (w == lastW && h == lastH && hash == lastHash && cachedGrad != null) return;
            lastW = w; lastH = h; lastHash = hash;
            clipPath.reset();
            clipPath.addCircle(cx, cy, rad, Path.Direction.CW);
            if (uiMode == 0) {
                cachedGrad = new LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad,
                    new int[]{Color.argb(isLightSurface ? 128 : 82, 255, 255, 255), Color.argb(isLightSurface ? 32 : 20, 255, 255, 255), Color.argb(isLightSurface ? 82 : 52, 255, 255, 255)},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
            } else if (uiMode == 4) {
                cachedGrad = new LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad,
                    new int[]{Color.parseColor("#7C5CE6"), Color.parseColor("#C850C0"), Color.parseColor("#FF9A62")},
                    null, Shader.TileMode.CLAMP);
            } else if (uiMode == 7) {
                cachedGrad = new LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad,
                    new int[]{colSurfaceElev, colSurface, colInset}, null, Shader.TileMode.CLAMP);
            } else if (uiMode == 8) {
                cachedGrad = new LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad,
                    new int[]{colInset, colSurfaceElev, colSurface, colSurfaceElev, colInset},
                    new float[]{0f, 0.25f, 0.50f, 0.75f, 1f}, Shader.TileMode.CLAMP);
            } else {
                cachedGrad = new LinearGradient(cx + rad, cy - rad, cx - rad, cy + rad,
                    colSurfaceElev, colSurface, Shader.TileMode.CLAMP);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                pressed = true;
                animate().scaleX(0.92f).scaleY(0.92f).setDuration(65).start();
                invalidate();
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                pressed = false;
                animate().scaleX(1f).scaleY(1f).setDuration(115).start();
                invalidate();
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float rad = dpf(27);
            float outRad = rad + dpf(4.0f);
            ensureShader(cx, cy, rad);

            pFill.setStyle(Paint.Style.FILL);
            pFill.setShader(null);
            pFill.setShadowLayer(0, 0, 0, Color.TRANSPARENT);
            pAlt.setStyle(Paint.Style.FILL);
            pAlt.setShader(null);
            pAlt.setShadowLayer(0, 0, 0, Color.TRANSPARENT);
            pRim.setStyle(Paint.Style.STROKE);
            pRim.setStrokeWidth(dpf(1.2f));
            pRim.setShadowLayer(0, 0, 0, Color.TRANSPARENT);

            if (pressed) {
                pFill.setColor(uiMode == 0 ? Color.argb(105, 255, 255, 255) : (uiMode == 4 ? Color.parseColor("#6E4AD8") : colInset));
                c.drawCircle(cx, cy, rad, pFill);
                pRim.setColor(uiMode == 3 ? Color.argb(230, 255, 196, 98) : (uiMode == 5 ? Color.argb(230, 96, 165, 250) : colHairline));
                c.drawCircle(cx, cy, rad - dpf(1), pRim);
            } else {
                switch (uiMode) {
                    case 0: // Crystal-Clear 3D Glass
                        pAlt.setStyle(Paint.Style.STROKE);
                        pAlt.setStrokeWidth(dpf(2.0f));
                        pAlt.setColor(Color.argb(isLightSurface ? 45 : 70, 255, 255, 255));
                        pAlt.setShadowLayer(dpf(7), 0, dpf(3.5f), Color.argb(36, 0, 0, 0));
                        c.drawCircle(cx, cy, rad, pAlt);
                        pFill.setShader(cachedGrad);
                        c.drawCircle(cx, cy, rad, pFill);
                        pRim.setColor(Color.argb(isLightSurface ? 165 : 115, 255, 255, 255));
                        c.drawCircle(cx, cy, rad, pRim);
                        break;
                    case 2: // Drop Shadow
                        pFill.setColor(colSurfaceElev);
                        pFill.setShadowLayer(dpf(8), 0, dpf(4.5f), Color.argb(56, 15, 23, 42));
                        c.drawCircle(cx, cy, rad, pFill);
                        pRim.setColor(colHairline);
                        c.drawCircle(cx, cy, rad, pRim);
                        break;
                    case 3: // Glow Effect
                        pFill.setColor(colSurface);
                        pFill.setShadowLayer(dpf(8), 0, 0, Color.argb(122, 255, 174, 62));
                        c.drawCircle(cx, cy, rad, pFill);
                        pRim.setStrokeWidth(dpf(1.5f));
                        pRim.setColor(Color.argb(232, 255, 196, 98));
                        c.drawCircle(cx, cy, rad, pRim);
                        break;
                    case 4: // Gradient Overlay
                        pFill.setShader(cachedGrad);
                        pFill.setShadowLayer(dpf(7), 0, dpf(3.5f), Color.argb(80, 124, 92, 230));
                        c.drawCircle(cx, cy, rad, pFill);
                        pRim.setColor(Color.argb(95, 255, 255, 255));
                        c.drawCircle(cx, cy, rad, pRim);
                        break;
                    case 5: // Outer Glow
                        pFill.setColor(colSurfaceElev);
                        pFill.setShadowLayer(dpf(8), 0, 0, Color.argb(128, 96, 165, 250));
                        c.drawCircle(cx, cy, rad, pFill);
                        pRim.setStrokeWidth(dpf(1.5f));
                        pRim.setColor(Color.argb(240, 255, 255, 255));
                        c.drawCircle(cx, cy, rad, pRim);
                        break;
                    case 6: // Silky Debossed Inner Shadow
                        pFill.setColor(colSurface);
                        c.drawCircle(cx, cy, rad, pFill);
                        c.save();
                        c.clipPath(clipPath);
                        pAlt.setStyle(Paint.Style.STROKE);
                        pAlt.setStrokeWidth(dpf(8));
                        pAlt.setColor(Color.TRANSPARENT);
                        pAlt.setShadowLayer(dpf(6), dpf(3.8f), dpf(3.8f), colShadowDark);
                        c.drawCircle(cx, cy, outRad, pAlt);
                        pAlt.setShadowLayer(dpf(5), -dpf(3.0f), -dpf(3.0f), colShadowLight);
                        c.drawCircle(cx, cy, outRad, pAlt);
                        c.restore();
                        pRim.setColor(colHairline);
                        c.drawCircle(cx, cy, rad, pRim);
                        break;
                    case 7: // Bevel & Emboss
                        pFill.setShader(cachedGrad);
                        pFill.setShadowLayer(dpf(7), 0, dpf(4), Color.argb(56, 15, 23, 42));
                        c.drawCircle(cx, cy, rad, pFill);
                        pRim.setStrokeWidth(dpf(1.8f));
                        pRim.setColor(colRim);
                        c.drawCircle(cx, cy, rad, pRim);
                        break;
                    case 8: // Satin
                        pFill.setShader(cachedGrad);
                        pFill.setShadowLayer(dpf(7), 0, dpf(3.5f), colShadowDark);
                        c.drawCircle(cx, cy, rad, pFill);
                        pRim.setColor(colRim);
                        c.drawCircle(cx, cy, rad, pRim);
                        break;
                    case 9: // Texture Overlay
                        pFill.setColor(colSurface);
                        pFill.setShadowLayer(dpf(7), 0, dpf(3.5f), colShadowDark);
                        c.drawCircle(cx, cy, rad, pFill);
                        pAlt.setShader(getGrainShader());
                        c.drawCircle(cx, cy, rad, pAlt);
                        pRim.setColor(colHairline);
                        c.drawCircle(cx, cy, rad, pRim);
                        break;
                    default: // Neumorphism (1)
                        pAlt.setColor(colSurface);
                        pAlt.setShadowLayer(dpf(8), dpf(3.5f), -dpf(3.5f), colShadowLight);
                        c.drawCircle(cx, cy, rad, pAlt);
                        pFill.setShader(cachedGrad);
                        pFill.setShadowLayer(dpf(9), -dpf(3.5f), dpf(5), colShadowDark);
                        c.drawCircle(cx, cy, rad, pFill);
                        pRim.setColor(colRim);
                        c.drawCircle(cx, cy, rad, pRim);
                        break;
                }
            }

            if (subText.isEmpty()) {
                float textY = cy - (numPaint.descent() + numPaint.ascent()) / 2f;
                c.drawText(numText, cx, textY, numPaint);
            } else {
                float numY = cy - dpf(2) - (numPaint.descent() + numPaint.ascent()) / 2f;
                c.drawText(numText, cx, numY - dpf(3), numPaint);
                c.drawText(subText, cx, cy + dpf(17), subPaint);
            }
        }
    }

    // ===== 3. BACKSPACE VECTOR ICON BUTTON =====
    private class NeoBackspaceBtn extends View {
        private final Paint icoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        NeoBackspaceBtn(Context ctx) {
            super(ctx);
            setClickable(true);
            icoPaint.setColor(colMuted);
            icoPaint.setStyle(Paint.Style.STROKE);
            icoPaint.setStrokeWidth(dpf(2f));
            icoPaint.setStrokeCap(Paint.Cap.ROUND);
            icoPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                animate().scaleX(0.88f).scaleY(0.88f).setDuration(65).start();
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                animate().scaleX(1f).scaleY(1f).setDuration(110).start();
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            icoPaint.setColor(colMuted);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float s = dpf(10);

            Path body = new Path();
            body.moveTo(cx - s * 1.1f, cy);
            body.lineTo(cx - s * 0.45f, cy - s * 0.72f);
            body.lineTo(cx + s * 1.0f, cy - s * 0.72f);
            body.lineTo(cx + s * 1.0f, cy + s * 0.72f);
            body.lineTo(cx - s * 0.45f, cy + s * 0.72f);
            body.close();
            c.drawPath(body, icoPaint);

            c.drawLine(cx - s * 0.05f, cy - s * 0.30f, cx + s * 0.55f, cy + s * 0.30f, icoPaint);
            c.drawLine(cx + s * 0.55f, cy - s * 0.30f, cx - s * 0.05f, cy + s * 0.30f, icoPaint);
        }
    }

    // ===== 4. MODE-AWARE CIRCLE BUTTON (All 10 Graphic Effects + Cached Shaders) =====
    private class NeoCircleBtn extends View {
        static final int ICON_SPEAKER = 1;
        static final int ICON_VIDEO = 2;
        static final int ICON_MUTE = 3;
        static final int ICON_MORE = 4;
        static final int ICON_END = 5;
        static final int ICON_KEYPAD = 6;
        static final int ICON_ACCEPT = 7;
        static final int ICON_CLOSE_DOWN = 8;

        static final int STYLE_NEUTRAL = 0;
        static final int STYLE_RED = 1;
        static final int STYLE_GREEN = 2;

        private final int iconType, style;
        private final float diameterPx;
        private boolean active = false;
        private boolean pressed = false;
        private LinearGradient cachedGrad = null;
        private LinearGradient cachedSpecialGrad = null;
        private int lastW = -1, lastH = -1, lastHash = 0;

        private final Paint pLight = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pDark = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint icoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private final Path clipPath = new Path();

        NeoCircleBtn(Context ctx, int iconType, int style, float diameterPx) {
            super(ctx);
            this.iconType = iconType;
            this.style = style;
            this.diameterPx = diameterPx;
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            setClickable(true);
            themedViewsList.add(this);
        }

        void setActive(boolean a) { this.active = a; invalidate(); }

        void refreshShaders() {
            lastHash = 0;
            cachedGrad = null;
            cachedSpecialGrad = null;
            invalidate();
        }

        private void ensureShaders(float cx, float cy, float rad) {
            int w = getWidth(), h = getHeight();
            int hash = (uiMode * 31) ^ colSurface ^ colInset ^ colSurfaceElev ^ colAccent;
            if (w == lastW && h == lastH && hash == lastHash && cachedGrad != null) return;
            lastW = w; lastH = h; lastHash = hash;
            clipPath.reset();
            clipPath.addCircle(cx, cy, rad, Path.Direction.CW);

            if (style == STYLE_RED) {
                cachedSpecialGrad = new LinearGradient(cx + rad, cy - rad, cx - rad, cy + rad, COL_RED, COL_RED_2, Shader.TileMode.CLAMP);
            } else if (style == STYLE_GREEN) {
                cachedSpecialGrad = new LinearGradient(cx + rad, cy - rad, cx - rad, cy + rad, COL_GREEN, COL_GREEN_2, Shader.TileMode.CLAMP);
            } else {
                cachedSpecialGrad = new LinearGradient(cx + rad, cy - rad, cx - rad, cy + rad, colAccent, colAccent2, Shader.TileMode.CLAMP);
            }

            if (uiMode == 0) {
                cachedGrad = new LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad,
                    new int[]{Color.argb(isLightSurface ? 128 : 82, 255, 255, 255), Color.argb(isLightSurface ? 32 : 20, 255, 255, 255), Color.argb(isLightSurface ? 82 : 52, 255, 255, 255)},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
            } else if (uiMode == 4) {
                cachedGrad = new LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad,
                    new int[]{Color.parseColor("#7C5CE6"), Color.parseColor("#C850C0"), Color.parseColor("#FF9A62")},
                    null, Shader.TileMode.CLAMP);
            } else if (uiMode == 7) {
                cachedGrad = new LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad,
                    new int[]{colSurfaceElev, colSurface, colInset}, null, Shader.TileMode.CLAMP);
            } else if (uiMode == 8) {
                cachedGrad = new LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad,
                    new int[]{colInset, colSurfaceElev, colSurface, colSurfaceElev, colInset},
                    new float[]{0f, 0.25f, 0.50f, 0.75f, 1f}, Shader.TileMode.CLAMP);
            } else {
                cachedGrad = new LinearGradient(cx + rad, cy - rad, cx - rad, cy + rad,
                    colSurfaceElev, colSurface, Shader.TileMode.CLAMP);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                pressed = true;
                animate().scaleX(0.91f).scaleY(0.91f).setDuration(65).start();
                invalidate();
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                pressed = false;
                animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                invalidate();
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float rad = diameterPx / 2f;
            float outRad = rad + dpf(4.25f);
            ensureShaders(cx, cy, rad);

            pDark.setStyle(Paint.Style.FILL);
            pDark.setShader(null);
            pDark.setShadowLayer(0, 0, 0, Color.TRANSPARENT);
            pLight.setStyle(Paint.Style.FILL);
            pLight.setShader(null);
            pLight.setShadowLayer(0, 0, 0, Color.TRANSPARENT);
            pRim.setStyle(Paint.Style.STROKE);
            pRim.setStrokeWidth(dpf(1.2f));
            pRim.setShadowLayer(0, 0, 0, Color.TRANSPARENT);

            if (style == STYLE_RED) {
                pDark.setShader(cachedSpecialGrad);
                pDark.setShadowLayer(dpf(9), -dpf(2), dpf(4.5f), COL_RED_SHADOW);
                c.drawCircle(cx, cy, rad, pDark);
                pRim.setColor(Color.parseColor("#66FFFFFF"));
            } else if (style == STYLE_GREEN) {
                pDark.setShader(cachedSpecialGrad);
                pDark.setShadowLayer(dpf(9), -dpf(2), dpf(4.5f), COL_GREEN_SHADOW);
                c.drawCircle(cx, cy, rad, pDark);
                pRim.setColor(Color.parseColor("#66FFFFFF"));
            } else if (active) {
                pDark.setShader(cachedSpecialGrad);
                pDark.setShadowLayer(dpf(9), -dpf(2), dpf(4.5f), colAccentShadow);
                c.drawCircle(cx, cy, rad, pDark);
                pRim.setColor(Color.parseColor("#77FFFFFF"));
            } else if (pressed) {
                pDark.setColor(uiMode == 0 ? Color.argb(105, 255, 255, 255) : (uiMode == 4 ? Color.parseColor("#6E4AD8") : colInset));
                c.drawCircle(cx, cy, rad, pDark);
                pRim.setColor(colHairline);
            } else {
                switch (uiMode) {
                    case 0: // Crystal-Clear 3D Glass
                        pLight.setStyle(Paint.Style.STROKE);
                        pLight.setStrokeWidth(dpf(2.2f));
                        pLight.setColor(Color.argb(isLightSurface ? 45 : 70, 255, 255, 255));
                        pLight.setShadowLayer(dpf(8), 0, dpf(4), Color.argb(36, 0, 0, 0));
                        c.drawCircle(cx, cy, rad, pLight);
                        pDark.setShader(cachedGrad);
                        c.drawCircle(cx, cy, rad, pDark);
                        pRim.setColor(Color.argb(isLightSurface ? 165 : 115, 255, 255, 255));
                        break;
                    case 2: // Drop Shadow
                        pDark.setColor(colSurfaceElev);
                        pDark.setShadowLayer(dpf(9), 0, dpf(5), Color.argb(58, 15, 23, 42));
                        c.drawCircle(cx, cy, rad, pDark);
                        pRim.setColor(colHairline);
                        break;
                    case 3: // Glow Effect (Warm Amber)
                        pDark.setColor(colSurface);
                        pDark.setShadowLayer(dpf(9), 0, 0, Color.argb(122, 255, 174, 62));
                        c.drawCircle(cx, cy, rad, pDark);
                        pRim.setStrokeWidth(dpf(1.5f));
                        pRim.setColor(Color.argb(232, 255, 196, 98));
                        break;
                    case 4: // Gradient Overlay
                        pDark.setShader(cachedGrad);
                        pDark.setShadowLayer(dpf(8), 0, dpf(4), Color.argb(82, 124, 92, 230));
                        c.drawCircle(cx, cy, rad, pDark);
                        pRim.setColor(Color.argb(95, 255, 255, 255));
                        break;
                    case 5: // Outer Glow (Cool Blue)
                        pDark.setColor(colSurfaceElev);
                        pDark.setShadowLayer(dpf(9), 0, 0, Color.argb(128, 96, 165, 250));
                        c.drawCircle(cx, cy, rad, pDark);
                        pRim.setStrokeWidth(dpf(1.5f));
                        pRim.setColor(Color.argb(240, 255, 255, 255));
                        break;
                    case 6: // Silky Debossed Inner Shadow
                        pDark.setColor(colSurface);
                        c.drawCircle(cx, cy, rad, pDark);
                        c.save();
                        c.clipPath(clipPath);
                        pLight.setStyle(Paint.Style.STROKE);
                        pLight.setStrokeWidth(dpf(8.5f));
                        pLight.setColor(Color.TRANSPARENT);
                        pLight.setShadowLayer(dpf(6.5f), dpf(4.0f), dpf(4.0f), colShadowDark);
                        c.drawCircle(cx, cy, outRad, pLight);
                        pLight.setShadowLayer(dpf(5.5f), -dpf(3.2f), -dpf(3.2f), colShadowLight);
                        c.drawCircle(cx, cy, outRad, pLight);
                        c.restore();
                        pRim.setColor(colHairline);
                        break;
                    case 7: // Bevel & Emboss
                        pDark.setShader(cachedGrad);
                        pDark.setShadowLayer(dpf(8), 0, dpf(4.5f), Color.argb(56, 15, 23, 42));
                        c.drawCircle(cx, cy, rad, pDark);
                        pRim.setStrokeWidth(dpf(1.8f));
                        pRim.setColor(colRim);
                        break;
                    case 8: // Satin
                        pDark.setShader(cachedGrad);
                        pDark.setShadowLayer(dpf(8), 0, dpf(4), colShadowDark);
                        c.drawCircle(cx, cy, rad, pDark);
                        pRim.setColor(colRim);
                        break;
                    case 9: // Texture Overlay
                        pDark.setColor(colSurface);
                        pDark.setShadowLayer(dpf(8), 0, dpf(4), colShadowDark);
                        c.drawCircle(cx, cy, rad, pDark);
                        pLight.setShader(getGrainShader());
                        c.drawCircle(cx, cy, rad, pLight);
                        pRim.setColor(colHairline);
                        break;
                    default: // Neumorphism (1)
                        pLight.setColor(colSurface);
                        pLight.setShadowLayer(dpf(8), dpf(3.5f), -dpf(3.5f), colShadowLight);
                        c.drawCircle(cx, cy, rad, pLight);
                        pDark.setShader(cachedGrad);
                        pDark.setShadowLayer(dpf(9), -dpf(3.5f), dpf(5), colShadowDark);
                        c.drawCircle(cx, cy, rad, pDark);
                        pRim.setColor(colRim);
                        break;
                }
            }
            c.drawCircle(cx, cy, rad, pRim);

            int strokeCol = (style != STYLE_NEUTRAL || active || uiMode == 4) ? Color.WHITE : colText;
            icoPaint.setColor(strokeCol);
            icoPaint.setStyle(Paint.Style.STROKE);
            icoPaint.setStrokeWidth(dpf(diameterPx < dpf(58) ? 1.9f : 2.15f));
            icoPaint.setStrokeCap(Paint.Cap.ROUND);
            icoPaint.setStrokeJoin(Paint.Join.ROUND);

            float s = diameterPx * 0.165f;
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
                c.drawRoundRect(oval, dpf(3.2f), dpf(3.2f), icoPaint);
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
                if (active) c.drawLine(cx - s * 0.82f, cy - s * 0.82f, cx + s * 0.82f, cy + s * 0.82f, icoPaint);
            } else if (iconType == ICON_MORE) {
                icoPaint.setStyle(Paint.Style.FILL);
                float g = s * 0.58f;
                c.drawCircle(cx - g, cy, dpf(2.3f), icoPaint);
                c.drawCircle(cx, cy, dpf(2.3f), icoPaint);
                c.drawCircle(cx + g, cy, dpf(2.3f), icoPaint);
            } else if (iconType == ICON_KEYPAD) {
                icoPaint.setStyle(Paint.Style.FILL);
                float g = s * 0.58f;
                for (int r = -1; r <= 1; r++) {
                    for (int col = -1; col <= 1; col++) {
                        c.drawCircle(cx + col * g, cy + r * g, dpf(2.1f), icoPaint);
                    }
                }
            } else if (iconType == ICON_CLOSE_DOWN) {
                Path p = new Path();
                p.moveTo(cx - s * 0.65f, cy - s * 0.25f);
                p.lineTo(cx, cy + s * 0.42f);
                p.lineTo(cx + s * 0.65f, cy - s * 0.25f);
                c.drawPath(p, icoPaint);
            } else if (iconType == ICON_END || iconType == ICON_ACCEPT) {
                drawHandset(c, cx, cy, diameterPx * 0.185f, iconType == ICON_END);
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
    }
}
