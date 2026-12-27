package com.suraj.wpphone;

import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.telecom.Call;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;

public class WpInCallActivity extends AppCompatActivity implements WpInCallService.CallStateListener {
    private TextView tvName, tvNumber, tvStatus;
    private LinearLayout incomingRow, activeControls;
    private Button btnMute, btnSpeaker, btnHold, btnEnd;
    private final Handler timerHandler = new Handler(Looper.getMainLooper());
    private long activeStartMs = 0;
    private boolean timerRunning = false;

    private final Runnable timerTick = new Runnable() {
        @Override
        public void run() {
            if (!timerRunning) return;
            long sec = Math.max(0, (System.currentTimeMillis() - activeStartMs) / 1000);
            long m = sec / 60;
            long s = sec % 60;
            tvStatus.setText(String.format("%02d:%02d", m, s));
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
        getWindow().setStatusBarColor(Color.parseColor("#05070c"));
        getWindow().setNavigationBarColor(Color.parseColor("#05070c"));

        setContentView(buildMetroUI());
        WpInCallService.listener = this;
        if (WpInCallService.currentCall != null) {
            updateUI(WpInCallService.currentCall, WpInCallService.currentCall.getState());
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        timerRunning = false;
        timerHandler.removeCallbacks(timerTick);
        if (WpInCallService.listener == this) {
            WpInCallService.listener = null;
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private GradientDrawable tileBg(String hex, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(hex));
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private Button makeMetroBtn(String label, String bgHex) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        b.setBackground(tileBg(bgHex, 14));
        return b;
    }

    private View buildMetroUI() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#05070c"));
        root.setPadding(dp(22), dp(52), dp(22), dp(28));

        TextView kicker = new TextView(this);
        kicker.setText("WINDOWS PHONE");
        kicker.setTextColor(Color.parseColor("#1BA1E2"));
        kicker.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        kicker.setTypeface(Typeface.DEFAULT_BOLD);
        kicker.setLetterSpacing(0.14f);
        root.addView(kicker);

        tvName = new TextView(this);
        tvName.setText("Calling...");
        tvName.setTextColor(Color.WHITE);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 42);
        tvName.setTypeface(Typeface.create("sans-serif-thin", Typeface.NORMAL));
        tvName.setPadding(0, dp(8), 0, 0);
        root.addView(tvName);

        tvNumber = new TextView(this);
        tvNumber.setText("");
        tvNumber.setTextColor(Color.parseColor("#A0FFFFFF"));
        tvNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        tvNumber.setPadding(0, dp(4), 0, 0);
        root.addView(tvNumber);

        tvStatus = new TextView(this);
        tvStatus.setText("dialing...");
        tvStatus.setTextColor(Color.parseColor("#1BA1E2"));
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvStatus.setPadding(0, dp(10), 0, 0);
        root.addView(tvStatus);

        View spacer = new View(this);
        root.addView(spacer, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Incoming Call Row (Answer / Ignore)
        incomingRow = new LinearLayout(this);
        incomingRow.setOrientation(LinearLayout.HORIZONTAL);
        incomingRow.setVisibility(View.GONE);
        Button btnAns = makeMetroBtn("answer", "#339933");
        Button btnDec = makeMetroBtn("ignore", "#E51400");
        LinearLayout.LayoutParams lpHalf = new LinearLayout.LayoutParams(0, dp(58), 1f);
        lpHalf.setMargins(0, 0, dp(8), 0);
        LinearLayout.LayoutParams lpHalf2 = new LinearLayout.LayoutParams(0, dp(58), 1f);
        lpHalf2.setMargins(dp(8), 0, 0, 0);
        btnAns.setOnClickListener(v -> WpInCallService.answerCall());
        btnDec.setOnClickListener(v -> WpInCallService.endOrRejectCall());
        incomingRow.addView(btnAns, lpHalf);
        incomingRow.addView(btnDec, lpHalf2);
        root.addView(incomingRow);

        // Active Call Controls (Mute / Speaker / Hold + End Call)
        activeControls = new LinearLayout(this);
        activeControls.setOrientation(LinearLayout.VERTICAL);

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(3);
        btnMute = makeMetroBtn("mute", "#18202E");
        btnSpeaker = makeMetroBtn("speaker", "#18202E");
        btnHold = makeMetroBtn("hold", "#18202E");

        btnMute.setOnClickListener(v -> {
            boolean on = WpInCallService.toggleMute();
            btnMute.setBackground(tileBg(on ? "#1BA1E2" : "#18202E", 14));
        });
        btnSpeaker.setOnClickListener(v -> {
            boolean on = WpInCallService.toggleSpeaker();
            btnSpeaker.setBackground(tileBg(on ? "#1BA1E2" : "#18202E", 14));
        });
        btnHold.setOnClickListener(v -> {
            boolean on = WpInCallService.toggleHold();
            btnHold.setBackground(tileBg(on ? "#1BA1E2" : "#18202E", 14));
        });

        Button[] rowBtns = new Button[]{btnMute, btnSpeaker, btnHold};
        for (int i = 0; i < rowBtns.length; i++) {
            GridLayout.LayoutParams glp = new GridLayout.LayoutParams();
            glp.width = 0;
            glp.height = dp(64);
            glp.columnSpec = GridLayout.spec(i, 1f);
            glp.setMargins(i == 0 ? 0 : dp(6), 0, i == 2 ? 0 : dp(6), dp(14));
            grid.addView(rowBtns[i], glp);
        }
        activeControls.addView(grid, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        btnEnd = makeMetroBtn("end call", "#E51400");
        btnEnd.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        btnEnd.setOnClickListener(v -> WpInCallService.endOrRejectCall());
        activeControls.addView(btnEnd, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(58)));

        root.addView(activeControls);
        return root;
    }

    private String lookupName(String number) {
        if (number == null || number.isEmpty()) return "";
        try {
            Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
            Cursor c = getContentResolver().query(uri, new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) return c.getString(0);
                } finally {
                    c.close();
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    private void updateUI(Call call, int state) {
        runOnUiThread(() -> {
            String num = "";
            if (call.getDetails() != null && call.getDetails().getHandle() != null) {
                num = call.getDetails().getHandle().getSchemeSpecificPart();
            }
            String contactName = lookupName(num);
            if (contactName != null && !contactName.isEmpty()) {
                tvName.setText(contactName);
                tvNumber.setText(num);
            } else {
                tvName.setText(num.isEmpty() ? "Unknown" : num);
                tvNumber.setText("mobile");
            }

            if (state == Call.STATE_RINGING) {
                tvStatus.setText("incoming call...");
                incomingRow.setVisibility(View.VISIBLE);
                activeControls.setVisibility(View.GONE);
            } else if (state == Call.STATE_DIALING || state == Call.STATE_CONNECTING) {
                tvStatus.setText("dialing...");
                incomingRow.setVisibility(View.GONE);
                activeControls.setVisibility(View.VISIBLE);
            } else if (state == Call.STATE_ACTIVE) {
                incomingRow.setVisibility(View.GONE);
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
                tvStatus.setText("call ended");
                timerHandler.postDelayed(this::finish, 700);
            }
        });
    }

    @Override
    public void onCallStateChanged(Call call, int state) {
        updateUI(call, state);
    }

    @Override
    public void onCallRemoved() {
        runOnUiThread(() -> {
            timerRunning = false;
            finish();
        });
    }
}
