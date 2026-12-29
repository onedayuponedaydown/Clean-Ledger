package com.local.myledger;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

@CapacitorPlugin(name = "AutoLedger")
public class AutoLedgerPlugin extends Plugin {

    private static AutoLedgerPlugin activeInstance = null;

    @Override
    public void load() {
        super.load();
        activeInstance = this;
    }

    @Override
    protected void handleOnDestroy() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        super.handleOnDestroy();
    }

    public static void notifyPaymentDetected(final JSONObject item) {
        final AutoLedgerPlugin instance = activeInstance;
        if (instance == null || item == null) return;
        Runnable task = () -> {
            try {
                JSObject payload = JSObject.fromJSONObject(item);
                instance.notifyListeners("paymentDetected", payload);
            } catch (Exception ignored) {
            }
        };
        Activity activity = instance.getActivity();
        if (activity != null) {
            activity.runOnUiThread(task);
        } else {
            task.run();
        }
    }

    @PluginMethod
    public void checkPermission(PluginCall call) {
        Context ctx = getContext();
        String enabledListeners = Settings.Secure.getString(
            ctx.getContentResolver(),
            "enabled_notification_listeners"
        );
        boolean listenerEnabled = enabledListeners != null && enabledListeners.contains(ctx.getPackageName());

        boolean postNotificationGranted = true;
        if (Build.VERSION.SDK_INT >= 33) {
            postNotificationGranted = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED;
        }

        JSObject ret = new JSObject();
        ret.put("granted", listenerEnabled);
        ret.put("postNotificationGranted", postNotificationGranted);
        call.resolve(ret);
    }

    @PluginMethod
    public void openPermissionSettings(PluginCall call) {
        try {
            Intent intent = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
            call.resolve();
        } catch (Exception e) {
            call.reject("无法打开通知使用权设置页: " + e.getMessage());
        }
    }

    @PluginMethod
    public void requestPostNotificationPermission(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33 && getActivity() != null) {
            if (ContextCompat.checkSelfPermission(getContext(), Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(
                    getActivity(),
                    new String[] { Manifest.permission.POST_NOTIFICATIONS },
                    10086
                );
            }
        }
        call.resolve();
    }

    @PluginMethod
    public void getPendingPayments(PluginCall call) {
        SharedPreferences prefs = getContext().getSharedPreferences(
            PaymentNotificationListener.PREFS_NAME,
            Context.MODE_PRIVATE
        );
        String raw = prefs.getString(PaymentNotificationListener.KEY_PENDING, "[]");
        JSObject ret = new JSObject();
        try {
            ret.put("items", new JSArray(raw));
        } catch (Exception e) {
            ret.put("items", new JSArray());
        }
        call.resolve(ret);
    }

    @PluginMethod
    public void getDebugLogs(PluginCall call) {
        SharedPreferences prefs = getContext().getSharedPreferences(
            PaymentNotificationListener.PREFS_NAME,
            Context.MODE_PRIVATE
        );
        String raw = prefs.getString(PaymentNotificationListener.KEY_DEBUG_LOGS, "[]");
        JSObject ret = new JSObject();
        try {
            ret.put("logs", new JSArray(raw));
        } catch (Exception e) {
            ret.put("logs", new JSArray());
        }
        call.resolve(ret);
    }

    @PluginMethod
    public void removePendingPayment(PluginCall call) {
        String id = call.getString("id");
        if (id == null || id.isEmpty()) {
            call.resolve();
            return;
        }
        SharedPreferences prefs = getContext().getSharedPreferences(
            PaymentNotificationListener.PREFS_NAME,
            Context.MODE_PRIVATE
        );
        try {
            JSONArray existing = new JSONArray(prefs.getString(PaymentNotificationListener.KEY_PENDING, "[]"));
            JSONArray kept = new JSONArray();
            for (int i = 0; i < existing.length(); i++) {
                JSONObject obj = existing.optJSONObject(i);
                if (obj != null && !id.equals(obj.optString("id"))) {
                    kept.put(obj);
                }
            }
            prefs.edit().putString(PaymentNotificationListener.KEY_PENDING, kept.toString()).apply();
        } catch (Exception ignored) {
        }
        call.resolve();
    }

    @PluginMethod
    public void clearPendingPayments(PluginCall call) {
        SharedPreferences prefs = getContext().getSharedPreferences(
            PaymentNotificationListener.PREFS_NAME,
            Context.MODE_PRIVATE
        );
        prefs.edit().putString(PaymentNotificationListener.KEY_PENDING, "[]").apply();
        call.resolve();
    }

    @PluginMethod
    public void addTestPayment(PluginCall call) {
        long now = System.currentTimeMillis();
        String dateStr = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date(now));
        try {
            JSONObject item = new JSONObject();
            item.put("id", "auto_test_" + now);
            item.put("type", "expense");
            item.put("amount", 28.50);
            item.put("source", "支付宝");
            item.put("packageName", "com.eg.android.AlipayGphone");
            item.put("remark", "瑞幸咖啡");
            item.put("rawText", "支付宝付款成功 ¥28.50 收款方：瑞幸咖啡");
            item.put("date", dateStr);
            item.put("timestamp", now);

            PaymentNotificationListener.enqueuePending(getContext(), item);
            notifyPaymentDetected(item);
            call.resolve(JSObject.fromJSONObject(item));
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }
}
