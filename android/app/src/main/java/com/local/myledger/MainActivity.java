package com.local.myledger;

import android.os.Bundle;
import androidx.activity.OnBackPressedCallback;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    private volatile boolean unlocked;
    private boolean prompting;
    private Button curtain;
    private BiometricPrompt prompt;

    boolean isUnlocked() { return unlocked; }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        boolean preview = "com.local.myledger.preview".equals(getPackageName());
        unlocked = preview;
        registerPlugin(AutoLedgerPlugin.class);
        super.onCreate(savedInstanceState);
        if (preview) {
            getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
                @Override public void handleOnBackPressed() {
                    bridge.getWebView().evaluateJavascript(
                        "window.ledgerBack ? window.ledgerBack() : false",
                        result -> {
                            if (!"true".equals(result)) moveTaskToBack(true);
                        });
                }
            });
            return;
        }
        curtain = new Button(this);
        curtain.setBackgroundColor(0xffeef2ff);
        curtain.setText("清爽记账 · 点击解锁");
        curtain.setOnClickListener(v -> authenticate());
        addContentView(curtain, new android.view.ViewGroup.LayoutParams(-1, -1));
        prompt = new BiometricPrompt(this, ContextCompat.getMainExecutor(this),
            new BiometricPrompt.AuthenticationCallback() {
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    prompting = false;
                    unlocked = true;
                    curtain.setVisibility(View.GONE);
                    bridge.getWebView().setVisibility(View.VISIBLE);
                    bridge.getWebView().evaluateJavascript("window.dispatchEvent(new Event('ledger-unlocked'))", null);
                }
                @Override public void onAuthenticationError(int code, CharSequence message) {
                    prompting = false;
                    curtain.setText(message + "\n点击重试");
                }
            });
    }

    private void authenticate() {
        if (prompting || unlocked) return;
        int methods = BiometricManager.Authenticators.BIOMETRIC_WEAK | BiometricManager.Authenticators.DEVICE_CREDENTIAL;
        if (BiometricManager.from(this).canAuthenticate(methods) != BiometricManager.BIOMETRIC_SUCCESS) {
            curtain.setText("请先在系统设置中启用锁屏密码或指纹，然后点击重试");
            return;
        }
        prompting = true;
        prompt.authenticate(new BiometricPrompt.PromptInfo.Builder()
            .setTitle("解锁清爽记账").setAllowedAuthenticators(methods).build());
    }

    @Override public void onResume() {
        super.onResume();
        if (!unlocked) {
            bridge.getWebView().setVisibility(View.INVISIBLE);
            authenticate();
        }
    }

    @Override public void onStop() {
        if (curtain != null) {
            unlocked = false;
            curtain.setVisibility(View.VISIBLE);
            bridge.getWebView().setVisibility(View.INVISIBLE);
        }
        super.onStop();
    }
}
