package com.suraj.wpphone;

import android.os.Bundle;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    public static volatile boolean isAppForeground = false;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        DirectCallPlugin.installCrashHandler(this);
        registerPlugin(DirectCallPlugin.class);
        super.onCreate(savedInstanceState);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                try {
                    if (getBridge() != null && getBridge().getWebView() != null) {
                        getBridge().getWebView().evaluateJavascript(
                            "(function(){try{return typeof window.__wpHandleSystemBack==='function'?window.__wpHandleSystemBack():'exit';}catch(e){return 'exit';}})();",
                            value -> {
                                if (value == null || !value.contains("handled")) {
                                    moveTaskToBack(true);
                                }
                            }
                        );
                        return;
                    }
                } catch (Exception e) {
                    DirectCallPlugin.logNativeError(MainActivity.this, "MainActivity.back", e);
                }
                moveTaskToBack(true);
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        isAppForeground = true;
    }

    @Override
    public void onPause() {
        isAppForeground = false;
        super.onPause();
    }
}
