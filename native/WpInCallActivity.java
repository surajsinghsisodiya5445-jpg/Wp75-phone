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

    private static final int LUMIA_BLACK = Color.parseColor("#000000");
    private static final int LUMIA_TILE = Color.parseColor("#181818");
    private static final int LUMIA_TILE_ACTIVE = Color.parseColor("#1BA1E2");
    private static final int LUMIA_RED = Color.parseColor("#FF1726");
    private static final int LUMIA_GREEN = Color.parseColor("#16A34A");
    private static final int LUMIA_CYAN = Color.parseColor("#1BA1E2");

    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ImageView photoBand;
    private View photoFade;
    private TextView tvKicker, tvName, tvNumber, tvStatus;
    private LinearLayout incomingBar, activeGrid;
    private TextView btnMute, btnSpeaker, btnHold, btnKeypad, btnAddCall, btnTorch, btnEnd;

    private boolean isMuted = false;
    private boolean isSpeaker = false;
    private boolean isHeld = false;
    private boolean isTorchOn = false;
    private String torchCameraId = null;
    private long callStartMs = 0L;
    private String currentNumber = "";
    private String currentName = "";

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
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(LUMIA_BLACK);

        photoBand = new ImageView(this);
        photoBand.setScaleType(ImageView.ScaleType.CENTER_CROP);
        photoBand.setVisibility(View.GONE);
        FrameLayout.LayoutParams photoLp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, dp(340), Gravity.TOP
        );
        root.addView(photoBand, photoLp);

        photoFade = new View(this);
        photoFade.setVisibility(View.GONE);
        photoFade.setBackground(new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{Color.parseColor("#55000000"), Color.parseColor("#D9000000"), LUMIA_BLACK}
        ));
        root.addView(photoFade, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, dp(350), Gravity.TOP
        ));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(48), dp(18), dp(22));
        root.addView(col, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        tvKicker = new TextView(this);
        tvKicker.setText("INCOMING CALL");
        tvKicker.setTextColor(LUMIA_CYAN);
        tvKicker.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvKicker.setLetterSpacing(0.16f);
        tvKicker.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        col.addView(tvKicker);

        tvName = new TextView(this);
        tvName.setTextColor(Color.WHITE);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 54);
        tvName.setLetterSpacing(-0.03f);
        tvName.setMaxLines(2);
        tvName.setIncludeFontPadding(false);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        nameLp.topMargin = dp(4);
        col.addView(tvName, nameLp);

        tvNumber = new TextView(this);
        tvNumber.setTextColor(Color.parseColor("#CFCFCF"));
        tvNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        numLp.topMargin = dp(6);
        col.addView(tvNumber, numLp);

        tvStatus = new TextView(this);
        tvStatus.setText("dialing...");
        tvStatus.setTextColor(LUMIA_CYAN);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        stLp.topMargin = dp(4);
        col.addView(tvStatus, stLp);

        col.addView(new View(this), new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        incomingBar = new LinearLayout(this);
        incomingBar.setOrientation(LinearLayout.HORIZONTAL);
        incomingBar.setVisibility(View.GONE);

        TextView btnDecline = makeLumiaTile("ignore", LUMIA_TILE, dp(58));
        btnDecline.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.reject(false, null);
            finish();
        });
        LinearLayout.LayoutParams decLp = new LinearLayout.LayoutParams(0, dp(58), 1f);
        decLp.rightMargin = dp(8);
        incomingBar.addView(btnDecline, decLp);

        TextView btnAnswer = makeLumiaTile("answer", LUMIA_GREEN, dp(58));
        btnAnswer.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.answer(0);
        });
        incomingBar.addView(btnAnswer, new LinearLayout.LayoutParams(0, dp(58), 1f));
        col.addView(incomingBar);

        activeGrid = new LinearLayout(this);
        activeGrid.setOrientation(LinearLayout.VERTICAL);

        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        btnMute = makeLumiaTile("mute", LUMIA_TILE, dp(54));
        btnSpeaker = makeLumiaTile("speaker", LUMIA_TILE, dp(54));
        btnHold = makeLumiaTile("hold", LUMIA_TILE, dp(54));
        addTriple(r1, btnMute, btnSpeaker, btnHold, 54);
        activeGrid.addView(r1);

        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        r2Lp.topMargin = dp(8);
        r2.setLayoutParams(r2Lp);
        btnKeypad = makeLumiaTile("keypad", LUMIA_TILE, dp(54));
        btnAddCall = makeLumiaTile("add call", LUMIA_TILE, dp(54));
        btnTorch = makeLumiaTile("torch", LUMIA_TILE, dp(54));
        addTriple(r2, btnKeypad, btnAddCall, btnTorch, 54);
        activeGrid.addView(r2);

        btnEnd = makeLumiaTile("end call", LUMIA_RED, dp(58));
        LinearLayout.LayoutParams endLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(58)
        );
        endLp.topMargin = dp(8);
        btnEnd.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c != null) c.disconnect();
            finish();
        });
        activeGrid.addView(btnEnd, endLp);

        col.addView(activeGrid);
        wireActions();
        return root;
    }

    private void wireActions() {
        btnMute.setOnClickListener(v -> {
            isMuted = !isMuted;
            invokeServiceVoid("setMuted", new Class<?>[]{boolean.class}, new Object[]{isMuted});
            btnMute.setBackgroundColor(isMuted ? LUMIA_TILE_ACTIVE : LUMIA_TILE);
        });

        btnSpeaker.setOnClickListener(v -> {
            isSpeaker = !isSpeaker;
            int route = isSpeaker ? CallAudioState.ROUTE_SPEAKER : CallAudioState.ROUTE_EARPIECE;
            boolean ok = invokeServiceVoid("setAudioRoute", new Class<?>[]{int.class}, new Object[]{route});
            if (!ok) {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) am.setSpeakerphoneOn(isSpeaker);
            }
            btnSpeaker.setBackgroundColor(isSpeaker ? LUMIA_TILE_ACTIVE : LUMIA_TILE);
        });

        btnHold.setOnClickListener(v -> {
            Call c = getCurrentCallSafe();
            if (c == null) return;
            isHeld = !isHeld;
            if (isHeld) c.hold(); else c.unhold();
            btnHold.setBackgroundColor(isHeld ? LUMIA_TILE_ACTIVE : LUMIA_TILE);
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
            btnTorch.setBackgroundColor(isTorchOn ? LUMIA_TILE_ACTIVE : LUMIA_TILE);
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
            tvKicker.setText("CONNECTED");
            incomingBar.setVisibility(View.GONE);
            activeGrid.setVisibility(View.VISIBLE);
            if (callStartMs == 0L) callStartMs = System.currentTimeMillis();
            long sec = Math.max(0L, (System.currentTimeMillis() - callStartMs) / 1000L);
            applyIdentity(caller, num, String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L));
        } else if (state == Call.STATE_DISCONNECTED) {
            finish();
            return;
        } else {
            tvKicker.setText("LUMIA PHONE");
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
            setPhotoBand(null);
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
            mainHandler.post(() -> setPhotoBand(finalBmp));
        });
    }

    private void setPhotoBand(Bitmap bmp) {
        if (bmp != null && bmp.getWidth() >= 140 && bmp.getHeight() >= 140) {
            photoBand.setImageBitmap(bmp);
            photoBand.setVisibility(View.VISIBLE);
            photoFade.setVisibility(View.VISIBLE);
        } else {
            photoBand.setImageDrawable(null);
            photoBand.setVisibility(View.GONE);
            photoFade.setVisibility(View.GONE);
        }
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

    private void addTriple(LinearLayout row, TextView b1, TextView b2, TextView b3, int h) {
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(h), 1f);
        lp1.rightMargin = dp(8);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(h), 1f);
        lp2.rightMargin = dp(8);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(0, dp(h), 1f);
        row.addView(b1, lp1);
        row.addView(b2, lp2);
        row.addView(b3, lp3);
    }

    private TextView makeLumiaTile(String label, int bgColor, int heightPx) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setBackgroundColor(bgColor);
        tv.setMinHeight(heightPx);
        return tv;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
