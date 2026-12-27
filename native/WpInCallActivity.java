package com.suraj.wpphone;

import android.app.Activity;
import android.content.Intent;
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
import android.widget.Toast;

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
    private TextView tvKicker, tvName, tvNumber, tvStatus, tvNoteBanner;
    private LinearLayout incomingBar, activeGrid, bottomBar;
    private TextView btnMute, btnSpeaker, btnHold, btnKeypad, btnAddCall, btnTorch, btnNote, btnEnd;

    private boolean isMuted = false;
    private boolean isSpeaker = false;
    private boolean isHeld = false;
    private boolean isTorchOn = false;
    private String torchCameraId = null;
    private long callStartMs = 0L;
    private String currentNumber = "";
    private String currentName = "";
    private String quickNote = "";

    private final Runnable syncLoop = new Runnable() {
        @Override
        public void run() {
            Call call = getCurrentCallSafe();
            if (call != null) {
                bindCall(call);
            }
            mainHandler.postDelayed(this, 800L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        unlockForCallScreen();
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

    private View buildUi() {
        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.parseColor("#06080D"));

        bgPhoto = new ImageView(this);
        bgPhoto.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bgPhoto.setVisibility(View.GONE);
        stage.addView(bgPhoto, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        scrimView = new View(this);
        applyCanvasBackdrop(false);
        stage.addView(scrimView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(52), dp(18), dp(28));
        stage.addView(content, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        tvKicker = new TextView(this);
        tvKicker.setText("WINDOWS PHONE");
        tvKicker.setTextColor(Color.parseColor("#FF2D3B"));
        tvKicker.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvKicker.setLetterSpacing(0.18f);
        tvKicker.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        content.addView(tvKicker);

        tvName = new TextView(this);
        tvName.setTextColor(Color.WHITE);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 62);
        tvName.setLetterSpacing(-0.04f);
        tvName.setMaxLines(1);
        tvName.setIncludeFontPadding(false);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        nameLp.topMargin = dp(4);
        content.addView(tvName, nameLp);

        tvNumber = new TextView(this);
        tvNumber.setTextColor(Color.parseColor("#D8E2EE"));
        tvNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        numLp.topMargin = dp(4);
        content.addView(tvNumber, numLp);

        tvStatus = new TextView(this);
        tvStatus.setText("calling...");
        tvStatus.setTextColor(Color.parseColor("#67C8FF"));
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        stLp.topMargin = dp(2);
        content.addView(tvStatus, stLp);

        tvNoteBanner = new TextView(this);
        tvNoteBanner.setVisibility(View.GONE);
        tvNoteBanner.setTextColor(Color.WHITE);
        tvNoteBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvNoteBanner.setPadding(dp(14), dp(10), dp(14), dp(10));
        tvNoteBanner.setBackground(glassDrawable("#44141D2B", "#33FFFFFF", dp(12)));
        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        noteLp.topMargin = dp(14);
        content.addView(tvNoteBanner, noteLp);

        content.addView(new View(this), new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        incomingBar = new LinearLayout(this);
        incomingBar.setOrientation(LinearLayout.HORIZONTAL);
        incomingBar.setVisibility(View.GONE);

        TextView btnDecline = makeGlassButton("decline", "#B8FF1726", "#66FFFFFF", dp(14));
        btnDecline.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.reject(false, null);
            finish();
        });
        LinearLayout.LayoutParams decLp = new LinearLayout.LayoutParams(0, dp(62), 1f);
        decLp.rightMargin = dp(10);
        incomingBar.addView(btnDecline, decLp);

        TextView btnAnswer = makeGlassButton("answer", "#CC16A34A", "#66FFFFFF", dp(14));
        btnAnswer.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.answer(0);
        });
        incomingBar.addView(btnAnswer, new LinearLayout.LayoutParams(0, dp(62), 1f));
        content.addView(incomingBar);

        activeGrid = new LinearLayout(this);
        activeGrid.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        btnMute = makeGlassButton("mute", "#38141D2B", "#38FFFFFF", dp(14));
        btnSpeaker = makeGlassButton("speaker", "#38141D2B", "#38FFFFFF", dp(14));
        btnHold = makeGlassButton("hold", "#38141D2B", "#38FFFFFF", dp(14));
        addRowButtons(row1, btnMute, btnSpeaker, btnHold, dp(56));
        activeGrid.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        r2Lp.topMargin = dp(10);
        row2.setLayoutParams(r2Lp);
        btnKeypad = makeGlassButton("keypad", "#38141D2B", "#38FFFFFF", dp(14));
        btnAddCall = makeGlassButton("add call", "#38141D2B", "#38FFFFFF", dp(14));
        btnTorch = makeGlassButton("torch", "#38141D2B", "#38FFFFFF", dp(14));
        addRowButtons(row2, btnKeypad, btnAddCall, btnTorch, dp(56));
        activeGrid.addView(row2);

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        bLp.topMargin = dp(10);
        bottomBar.setLayoutParams(bLp);

        btnNote = makeGlassButton("note", "#38141D2B", "#38FFFFFF", dp(14));
        LinearLayout.LayoutParams noteBtnLp = new LinearLayout.LayoutParams(0, dp(60), 1f);
        noteBtnLp.rightMargin = dp(10);
        bottomBar.addView(btnNote, noteBtnLp);

        btnEnd = makeGlassButton("end call", "#E6FF1726", "#55FFFFFF", dp(14));
        btnEnd.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.disconnect();
            finish();
        });
        bottomBar.addView(btnEnd, new LinearLayout.LayoutParams(0, dp(60), 2f));
        activeGrid.addView(bottomBar);

        content.addView(activeGrid);
        wireActions();
        return stage;
    }

    private void wireActions() {
        btnMute.setOnClickListener(v -> {
            isMuted = !isMuted;
            invokeServiceVoid("setMuted", new Class<?>[]{boolean.class}, new Object[]{isMuted});
            styleToggle(btnMute, isMuted);
        });

        btnSpeaker.setOnClickListener(v -> {
            isSpeaker = !isSpeaker;
            int route = isSpeaker ? CallAudioState.ROUTE_SPEAKER : CallAudioState.ROUTE_EARPIECE;
            boolean ok = invokeServiceVoid("setAudioRoute", new Class<?>[]{int.class}, new Object[]{route});
            if (!ok) {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) am.setSpeakerphoneOn(isSpeaker);
            }
            styleToggle(btnSpeaker, isSpeaker);
        });

        btnHold.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c == null) return;
            isHeld = !isHeld;
            if (isHeld) c.hold(); else c.unhold();
            styleToggle(btnHold, isHeld);
        });

        btnKeypad.setOnClickListener(v ->
            Toast.makeText(this, "Dialer keypad se DTMF use karein", Toast.LENGTH_SHORT).show()
        );

        btnAddCall.setOnClickListener(v -> {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        });

        btnTorch.setOnClickListener(v -> {
            isTorchOn = !isTorchOn;
            setTorch(isTorchOn);
            styleToggle(btnTorch, isTorchOn);
        });

        btnNote.setOnClickListener(v -> {
            quickNote = quickNote.isEmpty() ? "Callback later / note saved" : "";
            if (quickNote.isEmpty()) {
                tvNoteBanner.setVisibility(View.GONE);
            } else {
                tvNoteBanner.setText(quickNote);
                tvNoteBanner.setVisibility(View.VISIBLE);
            }
        });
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
            tvKicker.setText("INCOMING CALL");
            incomingBar.setVisibility(View.VISIBLE);
            activeGrid.setVisibility(View.GONE);
            applyIdentity(caller, num, "incoming...");
        } else if (state == Call.STATE_ACTIVE) {
            tvKicker.setText("WINDOWS PHONE");
            incomingBar.setVisibility(View.GONE);
            activeGrid.setVisibility(View.VISIBLE);
            if (callStartMs == 0L) callStartMs = System.currentTimeMillis();
            long sec = Math.max(0L, (System.currentTimeMillis() - callStartMs) / 1000L);
            applyIdentity(caller, num, String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L));
        } else if (state == Call.STATE_DISCONNECTED) {
            finish();
            return;
        } else {
            tvKicker.setText("WINDOWS PHONE");
            incomingBar.setVisibility(View.GONE);
            activeGrid.setVisibility(View.VISIBLE);
            applyIdentity(caller, num, state == Call.STATE_HOLDING ? "on hold" : "dialing...");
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
        tvNumber.setText(currentNumber);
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
                try (android.database.Cursor c = getContentResolver().query(
                    uri,
                    new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.PHOTO_URI},
                    null, null, null
                )) {
                    if (c != null && c.moveToFirst()) {
                        String foundName = c.getString(0);
                        String photoUri = c.getString(1);
                        if (foundName != null && !foundName.trim().isEmpty()) {
                            mainHandler.post(() -> {
                                if (currentName.equals(phone) || currentName.equals("Unknown")) {
                                    currentName = foundName.trim();
                                    tvName.setText(currentName);
                                }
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
            applyCanvasBackdrop(true);
        } else {
            bgPhoto.setImageDrawable(null);
            bgPhoto.setVisibility(View.GONE);
            applyCanvasBackdrop(false);
        }
    }

    private void applyCanvasBackdrop(boolean hasPhoto) {
        GradientDrawable grad = hasPhoto
            ? new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#C4060911"), Color.parseColor("#42060911"), Color.parseColor("#E805070C")}
            )
            : new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#0B1628"), Color.parseColor("#06080D"), Color.parseColor("#180A12")}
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

    private void addRowButtons(LinearLayout row, TextView b1, TextView b2, TextView b3, int h) {
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(h), 1f);
        lp1.rightMargin = dp(8);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(h), 1f);
        lp2.rightMargin = dp(8);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(0, dp(h), 1f);
        row.addView(b1, lp1);
        row.addView(b2, lp2);
        row.addView(b3, lp3);
    }

    private TextView makeGlassButton(String label, String fillHex, String strokeHex, int radiusPx) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setBackground(glassDrawable(fillHex, strokeHex, radiusPx));
        return tv;
    }

    private void styleToggle(TextView tv, boolean active) {
        tv.setBackground(glassDrawable(
            active ? "#CC1BA1E2" : "#38141D2B",
            active ? "#99FFFFFF" : "#38FFFFFF",
            dp(14)
        ));
    }

    private GradientDrawable glassDrawable(String fillHex, String strokeHex, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(fillHex));
        d.setCornerRadius(radiusPx);
        d.setStroke(dp(1), Color.parseColor(strokeHex));
        return d;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
