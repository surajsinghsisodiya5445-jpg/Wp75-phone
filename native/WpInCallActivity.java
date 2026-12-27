package com.suraj.wpphone;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.ContactsContract;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import org.json.JSONObject;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class WpInCallActivity extends AppCompatActivity implements WpInCallService.CallStateListener, SensorEventListener {
    private TextView tvName, tvNumber, tvStatus, tvDtmf, tvAvatar, tvHdBadge;
    private ImageView ivPhoto, bgPhoto;
    private FrameLayout avatarBox;
    private LinearLayout incomingBox, activeControls, dtmfBox, multiCallRow;
    private Button btnMute, btnAudio, btnHold, btnKeypad, btnAddCall, btnTorch, btnNote, btnSwap, btnMerge, btnEnd;
    private PowerManager.WakeLock proximityLock;
    private SensorManager sensorManager;
    private ObjectAnimator pulseAnim;
    private final Handler timerHandler = new Handler(Looper.getMainLooper());
    private long activeStartMs = 0;
    private boolean timerRunning = false;
    private boolean keypadVisible = false;
    private boolean torchOn = false;
    private String currentNumber = "";
    private String lastLoadedKey = "";
    private final ExecutorService bgExec = Executors.newSingleThreadExecutor();
    private StringBuilder dtmfBuffer = new StringBuilder();

    private final Runnable timerTick = new Runnable() {
        @Override
        public void run() {
            if (!timerRunning) return;
            long sec = Math.max(0, (System.currentTimeMillis() - activeStartMs) / 1000);
            tvStatus.setText(String.format("%02d:%02d", sec / 60, sec % 60));
            timerHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON |
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED |
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        );
        getWindow().setStatusBarColor(Color.parseColor("#050914"));
        getWindow().setNavigationBarColor(Color.parseColor("#04060c"));

        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                proximityLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "wpphone:proximity");
                proximityLock.acquire(3600000L);
            }
        } catch (Exception ignored) {}

        SharedPreferences sp = getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
        if (sp.getBoolean("flip_silence", true)) {
            sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
            if (sensorManager != null) {
                Sensor accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                if (accel != null) sensorManager.registerListener(this, accel, SensorManager.SENSOR_DELAY_NORMAL);
            }
        }

        setContentView(buildMetroUI());
        WpInCallService.listener = this;
        if (WpInCallService.currentCall != null) {
            loadCallerInfo(WpInCallService.currentCall);
            updateUI(WpInCallService.currentCall, WpInCallService.currentCall.getState());
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event == null || event.values == null || event.values.length < 3) return;
        if (WpInCallService.currentCall != null && WpInCallService.currentCall.getState() == Call.STATE_RINGING) {
            if (event.values[2] < -7.5f) WpInCallService.silenceRinger(this);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override
    protected void onDestroy() {
        super.onDestroy();
        timerRunning = false;
        timerHandler.removeCallbacks(timerTick);
        if (pulseAnim != null) pulseAnim.cancel();
        if (sensorManager != null) sensorManager.unregisterListener(this);
        if (torchOn) toggleTorch();
        try { if (proximityLock != null && proximityLock.isHeld()) proximityLock.release(); } catch (Exception ignored) {}
        bgExec.shutdownNow();
        if (WpInCallService.listener == this) WpInCallService.listener = null;
    }

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    private GradientDrawable tileBg(String hex, int radiusDp, boolean withBorder) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(hex));
        d.setCornerRadius(dp(radiusDp));
        if (withBorder) d.setStroke(dp(1), Color.parseColor("#44FFFFFF"));
        return d;
    }

    private Button makeBtn(String label, String bgHex, int textSp, boolean border) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setPadding(dp(6), 0, dp(6), 0);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        b.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        b.setBackground(tileBg(bgHex, 18, border));
        return b;
    }

    private void toggleTorch() {
        try {
            CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            if (cm != null && cm.getCameraIdList().length > 0) {
                torchOn = !torchOn;
                cm.setTorchMode(cm.getCameraIdList()[0], torchOn);
                btnTorch.setBackground(tileBg(torchOn ? "#1BA1E2" : "#38162234", 18, !torchOn));
            }
        } catch (Exception ignored) {}
    }

    private void promptInCallNote() {
        final EditText input = new EditText(this);
        input.setHint("Write note or number...");
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(Color.parseColor("#88FFFFFF"));
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Quick Call Note")
            .setView(input)
            .setPositiveButton("Save", (d, w) -> {
                String txt = input.getText().toString().trim();
                if (!txt.isEmpty() && currentNumber != null && !currentNumber.isEmpty()) {
                    try {
                        String tail = currentNumber.replaceAll("\\D", "");
                        if (tail.length() > 10) tail = tail.substring(tail.length() - 10);
                        SharedPreferences sp = getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
                        String existing = sp.getString("incall_notes_json", "{}");
                        JSONObject obj = new JSONObject(existing.isEmpty() ? "{}" : existing);
                        obj.put(tail, txt);
                        sp.edit().putString("incall_notes_json", obj.toString()).apply();
                    } catch (Exception ignored) {}
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private View buildMetroUI() {
        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.parseColor("#05070C"));

        bgPhoto = new ImageView(this);
        bgPhoto.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bgPhoto.setVisibility(View.GONE);
        stage.addView(bgPhoto, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        View scrim = new View(this);
        GradientDrawable scrimGrad = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.parseColor("#B8050914"), Color.parseColor("#7A05070C"), Color.parseColor("#E604060C")}
        );
        scrim.setBackground(scrimGrad);
        stage.addView(scrim, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(44), dp(18), dp(24));
        stage.addView(root, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView kicker = new TextView(this);
        kicker.setText("WINDOWS PHONE");
        kicker.setTextColor(Color.parseColor("#1BA1E2"));
        kicker.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        kicker.setTypeface(Typeface.DEFAULT_BOLD);
        kicker.setLetterSpacing(0.16f);
        topRow.addView(kicker);

        tvHdBadge = new TextView(this);
        tvHdBadge.setText("HD");
        tvHdBadge.setTextColor(Color.WHITE);
        tvHdBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tvHdBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvHdBadge.setPadding(dp(6), dp(2), dp(6), dp(2));
        tvHdBadge.setBackground(tileBg("#1BA1E2", 8, false));
        tvHdBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams hdLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hdLp.setMargins(dp(10), 0, 0, 0);
        topRow.addView(tvHdBadge, hdLp);
        root.addView(topRow);

        tvName = new TextView(this);
        tvName.setText("Calling...");
        tvName.setSingleLine(true);
        tvName.setEllipsize(TextUtils.TruncateAt.END);
        tvName.setTextColor(Color.WHITE);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 68);
        tvName.setLetterSpacing(-0.04f);
        tvName.setMaxLines(1);
        tvName.setIncludeFontPadding(false);
        tvName.setTypeface(Typeface.create("sans-serif-thin", Typeface.NORMAL));
        tvName.setPadding(0, dp(6), 0, 0);
        root.addView(tvName);

        tvNumber = new TextView(this);
        tvNumber.setTextColor(Color.parseColor("#99FFFFFF"));
        tvNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvNumber.setPadding(0, dp(3), 0, 0);
        root.addView(tvNumber);

        tvStatus = new TextView(this);
        tvStatus.setText("dialing...");
        tvStatus.setTextColor(Color.parseColor("#1BA1E2"));
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tvStatus.setPadding(0, dp(6), 0, 0);
        root.addView(tvStatus);

        avatarBox = new FrameLayout(this);
        avatarBox.setBackground(tileBg("#1BA1E2", 28, true));
        avatarBox.setClipToOutline(true);

        tvAvatar = new TextView(this);
        tvAvatar.setText("P");
        tvAvatar.setTextColor(Color.WHITE);
        tvAvatar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 44);
        tvAvatar.setTypeface(Typeface.create("sans-serif-thin", Typeface.NORMAL));
        tvAvatar.setGravity(Gravity.CENTER);
        avatarBox.addView(tvAvatar, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        ivPhoto = new ImageView(this);
        ivPhoto.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ivPhoto.setVisibility(View.GONE);
        avatarBox.addView(ivPhoto, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(112), dp(112));
        avLp.gravity = Gravity.CENTER_HORIZONTAL;
        avLp.setMargins(0, dp(20), 0, dp(10));
        root.addView(avatarBox, avLp);

        pulseAnim = ObjectAnimator.ofFloat(avatarBox, "alpha", 1f, 0.72f);
        pulseAnim.setDuration(1200);
        pulseAnim.setRepeatMode(ValueAnimator.REVERSE);
        pulseAnim.setRepeatCount(ValueAnimator.INFINITE);
        pulseAnim.start();

        dtmfBox = new LinearLayout(this);
        dtmfBox.setOrientation(LinearLayout.VERTICAL);
        dtmfBox.setVisibility(View.GONE);
        tvDtmf = new TextView(this);
        tvDtmf.setTextColor(Color.WHITE);
        tvDtmf.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        tvDtmf.setGravity(Gravity.CENTER);
        tvDtmf.setPadding(0, 0, 0, dp(6));
        dtmfBox.addView(tvDtmf);

        GridLayout dtmfGrid = new GridLayout(this);
        dtmfGrid.setColumnCount(3);
        String[] keys = {"1","2","3","4","5","6","7","8","9","*","0","#"};
        for (int i = 0; i < keys.length; i++) {
            final char ch = keys[i].charAt(0);
            Button kb = makeBtn(keys[i], "#38162234", 20, true);
            kb.setOnClickListener(v -> {
                WpInCallService.sendDtmf(ch);
                dtmfBuffer.append(ch);
                tvDtmf.setText(dtmfBuffer.toString());
            });
            GridLayout.LayoutParams glp = new GridLayout.LayoutParams();
            glp.width = 0;
            glp.height = dp(46);
            glp.columnSpec = GridLayout.spec(i % 3, 1f);
            glp.setMargins(dp(4), dp(4), dp(4), dp(4));
            dtmfGrid.addView(kb, glp);
        }
        dtmfBox.addView(dtmfGrid);
        root.addView(dtmfBox);

        View spacer = new View(this);
        root.addView(spacer, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        incomingBox = new LinearLayout(this);
        incomingBox.setOrientation(LinearLayout.VERTICAL);
        incomingBox.setVisibility(View.GONE);

        SharedPreferences sp = getSharedPreferences("wp_phone_prefs", Context.MODE_PRIVATE);
        String savedReplies = sp.getString("quick_replies", "Call you back|Busy right now");
        String[] quickMsgs = (savedReplies != null && !savedReplies.isEmpty()) ? savedReplies.split("\\|") : new String[]{"Call you back", "Busy right now"};

        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < Math.min(2, quickMsgs.length); i++) {
            final String qm = quickMsgs[i].trim();
            Button qb = makeBtn(qm, "#38162234", 12, true);
            qb.setOnClickListener(v -> WpInCallService.rejectWithMessage(qm));
            LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(0, dp(40), 1f);
            qlp.setMargins(i == 0 ? 0 : dp(6), 0, i == 0 ? dp(6) : 0, dp(10));
            quickRow.addView(qb, qlp);
        }
        incomingBox.addView(quickRow);

        Button btnSilence = makeBtn("silence ringer", "#38162234", 13, true);
        btnSilence.setOnClickListener(v -> WpInCallService.silenceRinger(this));
        LinearLayout.LayoutParams silLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
        silLp.setMargins(0, 0, 0, dp(10));
        incomingBox.addView(btnSilence, silLp);

        LinearLayout ansRow = new LinearLayout(this);
        ansRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnAns = makeBtn("answer", "#30D158", 18, false);
        Button btnDec = makeBtn("ignore", "#FF453A", 18, false);
        LinearLayout.LayoutParams lpHalf = new LinearLayout.LayoutParams(0, dp(58), 1f);
        lpHalf.setMargins(0, 0, dp(8), 0);
        LinearLayout.LayoutParams lpHalf2 = new LinearLayout.LayoutParams(0, dp(58), 1f);
        lpHalf2.setMargins(dp(8), 0, 0, 0);
        btnAns.setOnClickListener(v -> WpInCallService.answerCall());
        btnDec.setOnClickListener(v -> WpInCallService.endOrRejectCall());
        ansRow.addView(btnAns, lpHalf);
        ansRow.addView(btnDec, lpHalf2);
        incomingBox.addView(ansRow);
        root.addView(incomingBox);

        activeControls = new LinearLayout(this);
        activeControls.setOrientation(LinearLayout.VERTICAL);

        multiCallRow = new LinearLayout(this);
        multiCallRow.setOrientation(LinearLayout.HORIZONTAL);
        multiCallRow.setVisibility(View.GONE);
        btnSwap = makeBtn("swap calls", "#1BA1E2", 14, false);
        btnMerge = makeBtn("merge calls", "#30D158", 14, false);
        btnSwap.setOnClickListener(v -> WpInCallService.swapCalls());
        btnMerge.setOnClickListener(v -> {
            if (WpInCallService.mergeCalls()) tvStatus.setText("conference merged");
        });
        LinearLayout.LayoutParams mlp1 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        mlp1.setMargins(0, 0, dp(6), dp(10));
        LinearLayout.LayoutParams mlp2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        mlp2.setMargins(dp(6), 0, 0, dp(10));
        multiCallRow.addView(btnSwap, mlp1);
        multiCallRow.addView(btnMerge, mlp2);
        activeControls.addView(multiCallRow);

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(3);
        btnMute = makeBtn("mute", "#38162234", 14, true);
        btnAudio = makeBtn("speaker", "#38162234", 14, true);
        btnHold = makeBtn("hold", "#38162234", 14, true);
        btnKeypad = makeBtn("keypad", "#38162234", 14, true);
        btnAddCall = makeBtn("add call", "#38162234", 14, true);
        btnTorch = makeBtn("torch", "#38162234", 14, true);

        btnMute.setOnClickListener(v -> {
            boolean on = WpInCallService.toggleMute();
            btnMute.setBackground(tileBg(on ? "#1BA1E2" : "#38162234", 18, !on));
        });
        btnAudio.setOnClickListener(v -> {
            String route = WpInCallService.cycleAudioRoute();
            boolean active = !"earpiece".equals(route);
            btnAudio.setText("earpiece".equals(route) ? "speaker" : route);
            btnAudio.setBackground(tileBg(active ? "#1BA1E2" : "#38162234", 18, !active));
        });
        btnHold.setOnClickListener(v -> {
            boolean on = WpInCallService.toggleHold();
            btnHold.setBackground(tileBg(on ? "#1BA1E2" : "#38162234", 18, !on));
        });
        btnKeypad.setOnClickListener(v -> {
            keypadVisible = !keypadVisible;
            dtmfBox.setVisibility(keypadVisible ? View.VISIBLE : View.GONE);
            avatarBox.setVisibility(keypadVisible ? View.GONE : View.VISIBLE);
            btnKeypad.setBackground(tileBg(keypadVisible ? "#1BA1E2" : "#38162234", 18, !keypadVisible));
        });
        btnAddCall.setOnClickListener(v -> {
            Intent dialer = new Intent(this, MainActivity.class);
            dialer.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(dialer);
        });
        btnTorch.setOnClickListener(v -> toggleTorch());

        Button[] rowBtns = new Button[]{btnMute, btnAudio, btnHold, btnKeypad, btnAddCall, btnTorch};
        for (int i = 0; i < rowBtns.length; i++) {
            GridLayout.LayoutParams glp = new GridLayout.LayoutParams();
            glp.width = 0;
            glp.height = dp(54);
            glp.columnSpec = GridLayout.spec(i % 3, 1f);
            glp.setMargins(dp(4), 0, dp(4), dp(8));
            grid.addView(rowBtns[i], glp);
        }
        activeControls.addView(grid, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        btnNote = makeBtn("note", "#38162234", 15, true);
        btnNote.setOnClickListener(v -> promptInCallNote());
        btnEnd = makeBtn("end call", "#FF453A", 18, false);
        btnEnd.setOnClickListener(v -> WpInCallService.endOrRejectCall());

        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(0, dp(56), 0.34f);
        noteLp.setMargins(0, dp(4), dp(8), 0);
        LinearLayout.LayoutParams endLp = new LinearLayout.LayoutParams(0, dp(56), 0.66f);
        endLp.setMargins(0, dp(4), 0, 0);
        bottomRow.addView(btnNote, noteLp);
        bottomRow.addView(btnEnd, endLp);
        activeControls.addView(bottomRow);

        root.addView(activeControls);
        return stage;
    }

    private void loadCallerInfo(Call call) {
        if (WpInCallService.isConference(call)) {
            lastLoadedKey = "__CONF__";
            tvName.setText("Conference Call");
            int cnt = call.getChildren() != null ? call.getChildren().size() : 2;
            tvNumber.setText(cnt + " callers connected");
            tvAvatar.setText("C");
            ivPhoto.setVisibility(View.GONE);
            tvAvatar.setVisibility(View.VISIBLE);
            return;
        }
        String number = "";
        if (call.getDetails() != null && call.getDetails().getHandle() != null) {
            number = call.getDetails().getHandle().getSchemeSpecificPart();
        }
        currentNumber = number;
        final String key = number != null ? number : "";
        if (key.equals(lastLoadedKey)) return;
        lastLoadedKey = key;

        // Instant fallback display so UI renders in <1ms
        String fallback = key.isEmpty() ? "Unknown" : key;
        tvName.setText(fallback);
        tvNumber.setText("mobile");
        tvAvatar.setText(fallback.substring(0, 1).toUpperCase());
        ivPhoto.setVisibility(View.GONE);
        tvAvatar.setVisibility(View.VISIBLE);

        if (key.isEmpty()) return;
        bgExec.execute(() -> {
            String contactName = "";
            long contactId = -1;
            try {
                Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(key));
                Cursor c = getContentResolver().query(uri, new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup._ID}, null, null, null);
                if (c != null) {
                    try { if (c.moveToFirst()) { contactName = c.getString(0); contactId = c.getLong(1); } } finally { c.close(); }
                }
            } catch (Exception ignored) {}

            Bitmap photo = null;
            if (contactId >= 0) {
                try {
                    Uri cUri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId);
                    InputStream is = ContactsContract.Contacts.openContactPhotoInputStream(getContentResolver(), cUri, true);
                    if (is != null) { photo = BitmapFactory.decodeStream(is); is.close(); }
                } catch (Exception ignored) {}
            }

            final String fName = contactName;
            final Bitmap fPhoto = photo;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || !key.equals(lastLoadedKey)) return;
                if (fName != null && !fName.isEmpty()) {
                    tvName.setText(fName);
                    tvNumber.setText(key);
                    tvAvatar.setText(fName.substring(0, 1).toUpperCase());
                }
                if (fPhoto != null) {
                    ivPhoto.setImageBitmap(fPhoto);
                    ivPhoto.setVisibility(View.VISIBLE);
                    tvAvatar.setVisibility(View.GONE);
                    if (bgPhoto != null) { bgPhoto.setImageBitmap(fPhoto); bgPhoto.setVisibility(View.VISIBLE); }
                } else if (bgPhoto != null) {
                    bgPhoto.setVisibility(View.GONE);
                }
            });
        });
    }

    @Override
    public void onAudioStateChanged(boolean muted, int route) {
        runOnUiThread(() -> {
            btnMute.setBackground(tileBg(muted ? "#1BA1E2" : "#38162234", 18, !muted));
            if (route == CallAudioState.ROUTE_BLUETOOTH) {
                btnAudio.setText("bluetooth");
                btnAudio.setBackground(tileBg("#1BA1E2", 18, false));
            } else if (route == CallAudioState.ROUTE_SPEAKER) {
                btnAudio.setText("speaker");
                btnAudio.setBackground(tileBg("#1BA1E2", 18, false));
            } else {
                btnAudio.setText("speaker");
                btnAudio.setBackground(tileBg("#38162234", 18, true));
            }
        });
    }

    private void updateUI(Call call, int state) {
        runOnUiThread(() -> {
            loadCallerInfo(call);
            boolean isHd = call.getDetails() != null && call.getDetails().hasProperty(Call.Details.PROPERTY_HIGH_DEF_AUDIO);
            tvHdBadge.setVisibility(isHd ? View.VISIBLE : View.GONE);
            multiCallRow.setVisibility(WpInCallService.hasSecondCall() ? View.VISIBLE : View.GONE);
            boolean onHold = (state == Call.STATE_HOLDING);
            btnHold.setBackground(tileBg(onHold ? "#1BA1E2" : "#38162234", 18, !onHold));

            if (state == Call.STATE_RINGING) {
                tvStatus.setText("incoming call...");
                incomingBox.setVisibility(View.VISIBLE);
                activeControls.setVisibility(View.GONE);
            } else if (state == Call.STATE_DIALING || state == Call.STATE_CONNECTING) {
                tvStatus.setText("dialing...");
                incomingBox.setVisibility(View.GONE);
                activeControls.setVisibility(View.VISIBLE);
            } else if (state == Call.STATE_ACTIVE) {
                incomingBox.setVisibility(View.GONE);
                activeControls.setVisibility(View.VISIBLE);
                if (!timerRunning) {
                    activeStartMs = System.currentTimeMillis();
                    timerRunning = true;
                    timerHandler.post(timerTick);
                }
            } else if (state == Call.STATE_HOLDING) {
                tvStatus.setText("on hold");
            } else if (state == Call.STATE_DISCONNECTED) {
                timerRunning = false;
                dtmfBuffer.setLength(0);
                tvStatus.setText("call ended");
                timerHandler.postDelayed(this::finish, 700);
            }
        });
    }

    @Override
    public void onCallStateChanged(Call call, int state) { updateUI(call, state); }

    @Override
    public void onCallRemoved() {
        runOnUiThread(() -> { timerRunning = false; dtmfBuffer.setLength(0); finish(); });
    }
}
