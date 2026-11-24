package org.lindroid.ui;

import android.app.Activity;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public class BiometricPromptActivity extends Activity {
    public static final String EXTRA_REQ_ID = "req_id";
    public static final String EXTRA_REASON = "reason";

    private static final ConcurrentHashMap<String, CompletableFuture<String>> PENDING = new ConcurrentHashMap<>();
    private CancellationSignal cancelSignal;
    private String reqId;

    public static CompletableFuture<String> registerRequest(String id) {
        CompletableFuture<String> future = new CompletableFuture<>();
        PENDING.put(id, future);
        return future;
    }

    public static void completeRequest(String id, String resultJson) {
        if (id == null) return;
        CompletableFuture<String> future = PENDING.remove(id);
        if (future != null) {
            future.complete(resultJson);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        reqId = getIntent() != null ? getIntent().getStringExtra(EXTRA_REQ_ID) : null;
        String reason = getIntent() != null ? getIntent().getStringExtra(EXTRA_REASON) : null;
        if (reason == null || reason.isEmpty()) {
            reason = "Authenticate Linux session";
        }

        cancelSignal = new CancellationSignal();
        BiometricPrompt prompt = new BiometricPrompt.Builder(this)
                .setTitle("Lindroid Authentication")
                .setSubtitle(reason)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButton("Cancel", getMainExecutor(), (dialog, which) -> {
                    completeRequest(reqId, "{\"ok\":false,\"authenticated\":false,\"error\":\"Canceled\"}");
                    finish();
                })
                .build();

        prompt.authenticate(cancelSignal, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
            @Override
            public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                completeRequest(reqId, "{\"ok\":true,\"authenticated\":true}");
                finish();
            }

            @Override
            public void onAuthenticationError(int errorCode, CharSequence errString) {
                String msg = errString != null ? errString.toString().replace("\"", "'") : "Error";
                completeRequest(reqId, "{\"ok\":false,\"authenticated\":false,\"error\":\"" + msg + "\"}");
                finish();
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (cancelSignal != null && !cancelSignal.isCanceled()) {
            cancelSignal.cancel();
        }
        completeRequest(reqId, "{\"ok\":false,\"authenticated\":false,\"error\":\"Dismissed\"}");
    }
}
