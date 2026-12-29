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
import androidx.activity.result.ActivityResult;
import com.getcapacitor.annotation.ActivityCallback;
import java.io.OutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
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
        if (instance == null || item == null || !instance.unlocked()) return;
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

    private boolean unlocked() {
        Activity activity = getActivity();
        return activity instanceof MainActivity && ((MainActivity) activity).isUnlocked();
    }

    @PluginMethod
    public void loadLedger(PluginCall call) {
        JSObject ret = new JSObject();
        if (!unlocked()) {
            ret.put("locked", true);
            call.resolve(ret);
            return;
        }
        try {
            SecureStore.read(getContext(), PaymentNotificationListener.KEY_PENDING, "[]");
            SecureStore.read(getContext(), PaymentNotificationListener.KEY_DEBUG_LOGS, "[]");
            ret.put("data", SecureStore.read(getContext(), "ledger", ""));
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("账本无法解密，原数据已保留");
        }
    }

    @PluginMethod
    public void saveLedger(PluginCall call) {
        if (!unlocked()) { call.reject("请先解锁"); return; }
        try {
            String value = call.getString("data");
            new JSONObject(value);
            SecureStore.write(getContext(), "ledger", value);
            call.resolve();
        } catch (Exception e) {
            call.reject("加密保存失败");
        }
    }

    private void readList(PluginCall call, String key, String field) {
        if (!unlocked()) { call.reject("请先解锁"); return; }
        try {
            JSObject ret = new JSObject();
            ret.put(field, new JSArray(SecureStore.read(getContext(), key, "[]")));
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("记录读取失败");
        }
    }

    @PluginMethod public void getPendingPayments(PluginCall call) {
        readList(call, PaymentNotificationListener.KEY_PENDING, "items");
    }

    @PluginMethod public void getDebugLogs(PluginCall call) {
        readList(call, PaymentNotificationListener.KEY_DEBUG_LOGS, "logs");
    }

    @PluginMethod
    public void removePendingPayment(PluginCall call) {
        if (!unlocked()) { call.reject("请先解锁"); return; }
        synchronized (PaymentNotificationListener.class) {
            try {
                String id = call.getString("id");
                String key = PaymentNotificationListener.KEY_PENDING;
                JSONArray existing = new JSONArray(SecureStore.read(getContext(), key, "[]"));
                JSONArray kept = new JSONArray();
                for (int i = 0; i < existing.length(); i++) {
                    JSONObject obj = existing.getJSONObject(i);
                    if (!id.equals(obj.optString("id"))) kept.put(obj);
                }
                SecureStore.write(getContext(), key, kept.toString());
                call.resolve();
            } catch (Exception e) {
                call.reject("待确认记录保存失败");
            }
        }
    }

    @PluginMethod
    public void exportFile(PluginCall call) {
        if (!unlocked()) { call.reject("请先解锁"); return; }
        boolean csv = Boolean.TRUE.equals(call.getBoolean("csv"));
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(csv ? "text/csv" : "application/json")
            .putExtra(Intent.EXTRA_TITLE, csv ? "账单流水.csv" : "清爽记账_加密备份.json");
        startActivityForResult(call, intent, "writeDocument");
    }

    @ActivityCallback
    private void writeDocument(PluginCall call, ActivityResult result) {
        if (call == null) return;
        Intent data = result.getData();
        if (result.getResultCode() != Activity.RESULT_OK || data == null || data.getData() == null) {
            call.reject("已取消导出");
            return;
        }
        byte[] payload = call.getString("data").getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = getContext().getContentResolver().openOutputStream(data.getData(), "wt")) {
            out.write(payload);
        } catch (Exception e) {
            call.reject("写入失败，请选择手机本地下载目录");
            return;
        }
        try (InputStream in = getContext().getContentResolver().openInputStream(data.getData())) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) digest.update(buf, 0, n);
            if (!MessageDigest.isEqual(digest.digest(), digest.digest(payload))) {
                call.reject("文件校验失败，请重新导出");
                return;
            }
        } catch (Exception e) {
            call.reject("无法核对文件，请重试并选择手机本地下载目录");
            return;
        }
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
