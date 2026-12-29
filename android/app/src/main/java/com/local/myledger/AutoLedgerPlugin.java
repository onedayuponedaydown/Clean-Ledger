package com.local.myledger;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.app.NotificationChannel;
import android.content.ComponentName;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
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
        NotificationManager manager = ctx.getSystemService(NotificationManager.class);
        ComponentName listener = new ComponentName(ctx, PaymentNotificationListener.class);
        boolean listenerEnabled = Build.VERSION.SDK_INT >= 27
            ? manager.isNotificationListenerAccessGranted(listener)
            : NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.getPackageName());
        if (listenerEnabled && !PaymentNotificationListener.connected) {
            PaymentNotificationListener.reconnect(ctx);
        }
        boolean postNotificationGranted = manager.areNotificationsEnabled();

        JSObject ret = new JSObject();
        ret.put("granted", listenerEnabled);
        ret.put("connected", PaymentNotificationListener.connected);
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
    public void testListener(PluginCall call) {
        Context ctx = getContext();
        NotificationManager manager = ctx.getSystemService(NotificationManager.class);
        String channel = PaymentNotificationListener.PROBE_TAG;
        try {
            if (!manager.areNotificationsEnabled()) {
                call.reject("请先开启提醒通知再自检");
                return;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(new NotificationChannel(
                    channel, "监听自检", NotificationManager.IMPORTANCE_DEFAULT));
                if (manager.getNotificationChannel(channel).getImportance() == NotificationManager.IMPORTANCE_NONE) {
                    call.reject("请开启监听自检通知渠道");
                    return;
                }
            }
            manager.notify(channel, 1, new NotificationCompat.Builder(ctx, channel)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("清爽记账监听自检")
                .setContentText("此通知不会生成账单")
                .setTimeoutAfter(8000)
                .build());
            call.resolve();
        } catch (RuntimeException e) {
            call.reject("无法发送自检通知，请检查通知权限");
        }
    }
}
