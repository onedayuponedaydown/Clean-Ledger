package com.local.myledger;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

public class PaymentNotificationListener extends NotificationListenerService {

    public static final String PREFS_NAME = "auto_ledger_prefs";
    public static final String KEY_PENDING = "pending_records";
    public static final String KEY_DEBUG_LOGS = "debug_logs";
    private static final String CHANNEL_ID = "auto_ledger_confirm_channel";
    private static final int MAX_PENDING = 50;
    private static final int MAX_DEBUG_LOGS = 15;

    private static final Pattern AMOUNT_PATTERN_CURRENCY = Pattern.compile(
        "(?:[¥￥]|RMB|人民币)\\s*([0-9]+(?:,[0-9]{3})*(?:\\.[0-9]{1,2})?)"
    );
    private static final Pattern AMOUNT_PATTERN_YUAN = Pattern.compile(
        "([0-9]+(?:,[0-9]{3})*(?:\\.[0-9]{1,2})?)\\s*元"
    );
    private static final Pattern AMOUNT_PATTERN_AFTER_KEYWORD = Pattern.compile(
        "(?:已支付|支付成功|支付|付款|支出|消费|扣款|扣费|收款|到账|入账|收入|退款|转出|转入|金额)\\s*[:：]?\\s*(?:[¥￥]|RMB|人民币)?\\s*([0-9]+(?:,[0-9]{3})*(?:\\.[0-9]{1,2})?)"
    );
    private static final Pattern AMOUNT_PATTERN_DECIMAL_FALLBACK = Pattern.compile(
        "(?<![0-9])([0-9]+(?:,[0-9]{3})*\\.[0-9]{1,2})(?![0-9])"
    );
    private static final Pattern MERCHANT_PATTERN = Pattern.compile(
        "(?:收款方|商户|付款给|向|在)[:：]?\\s*([^，,。；;\\s\\n]{2,20})"
    );

    private static String lastSignature = "";
    private static long lastTimestamp = 0L;

    static volatile boolean connected;
    static final String PROBE_TAG = "ledger_listener_probe";

    private static long lastRebind = -30000L;

    static synchronized void reconnect(Context context) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (connected || now - lastRebind < 30000L) return;
        lastRebind = now;
        try {
            requestRebind(new ComponentName(context, PaymentNotificationListener.class));
        } catch (RuntimeException e) {
            appendDebugLog(context, "系统", "", "重连失败，请重新授权");
        }
    }

    @Override
    public void onListenerConnected() {
        connected = true;
        appendDebugLog(this, "系统", "", "监听已连接");
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
        appendDebugLog(this, "系统", "", "监听断开，尝试重连");
        reconnect(this);
    }

    @Override
    public void onDestroy() {
        connected = false;
        super.onDestroy();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        if (pkg == null) return;
        if (pkg.equals(getPackageName())) {
            if (PROBE_TAG.equals(sbn.getTag())) {
                appendDebugLog(this, "系统", "", "自检通过，已收到测试通知");
                getSystemService(NotificationManager.class).cancel(PROBE_TAG, sbn.getId());
            }
            return;
        }

        Notification notification = sbn.getNotification();
        Bundle extras = notification == null ? null : notification.extras;
        String title = extras == null ? "" : safeString(extras.getCharSequence(Notification.EXTRA_TITLE));
        String body = notificationBody(extras);
        String fullText = (title + " " + body).trim();
        String sourceLabel = resolveSourceLabel(pkg, fullText);
        if (sourceLabel == null) return;
        if (fullText.isEmpty()) {
            appendDebugLog(this, sourceLabel, "", "通知没有可读内容");
            return;
        }

        if (!looksLikePayment(pkg, fullText)) {
            appendDebugLog(this, sourceLabel, "", "跳过(非支付关键词)");
            return;
        }

        Double amount = extractAmount(pkg, fullText);
        if (amount == null || amount <= 0.0 || amount > 10000000.0) {
            appendDebugLog(this, sourceLabel, "", "跳过(未提取到金额)");
            return;
        }

        long now = System.currentTimeMillis();
        String sig = pkg + "|" + String.format(Locale.US, "%.2f", amount) + "|" + body;
        if (sig.equals(lastSignature) && (now - lastTimestamp) < 15000L) {
            return;
        }
        lastSignature = sig;
        lastTimestamp = now;

        String type = isIncomeText(fullText) ? "income" : "expense";
        String remark = extractRemark(title, body, sourceLabel);
        String dateStr = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date(now));

        try {
            JSONObject item = new JSONObject();
            item.put("id", "auto_" + now + "_" + ((int) (Math.random() * 9000) + 1000));
            item.put("type", type);
            item.put("amount", Math.round(amount * 100.0) / 100.0);
            item.put("source", sourceLabel);
            item.put("packageName", pkg);
            item.put("remark", remark);
            item.put("rawText", fullText.length() > 120 ? fullText.substring(0, 120) : fullText);
            item.put("date", dateStr);
            item.put("timestamp", now);

            enqueuePending(this, item);
            appendDebugLog(this, sourceLabel, "", "已识别 ¥" + String.format(Locale.US, "%.2f", amount));
            AutoLedgerPlugin.notifyPaymentDetected(item);
            showConfirmNotification(item);
        } catch (Exception e) {
            appendDebugLog(this, sourceLabel, "", "处理异常 " + e.getClass().getSimpleName());
        }
    }

    private String notificationBody(Bundle extras) {
        if (extras == null) return "";
        // Only inspect the latest message, never scan earlier payments in a conversation.
        android.os.Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null && messages.length > 0 && messages[messages.length - 1] instanceof Bundle) {
            String latest = safeString(((Bundle) messages[messages.length - 1]).getCharSequence("text"));
            if (!latest.isEmpty()) return latest;
        }
        String text = safeString(extras.getCharSequence(Notification.EXTRA_TEXT));
        String big = safeString(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (!big.isEmpty()) {
            if (big.contains(text)) return big;
            if (text.contains(big)) return text;
            return text + " " + big;
        }
        CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null && lines.length > 0) {
            String latest = safeString(lines[lines.length - 1]);
            if (!latest.isEmpty()) return latest;
        }
        return text;
    }

    private String safeString(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }

    private String resolveSourceLabel(String pkg, String fullText) {
        if ("com.eg.android.AlipayGphone".equals(pkg)) return "支付宝";
        if ("com.tencent.mm".equals(pkg)) return "微信支付";
        if ("com.unionpay".equals(pkg)) return "云闪付";
        if (pkg.contains("mms") || pkg.contains("messaging") || pkg.contains("sms")) {
            if (containsAny(fullText, "银行", "储蓄卡", "信用卡", "尾号", "动账", "交易", "消费", "支出", "入账")) {
                return "银行短信";
            }
            return null;
        }
        if (pkg.contains("bank") || pkg.contains("cmb") || pkg.contains("icbc") ||
            pkg.contains("ccb") || pkg.contains("abchina") || pkg.contains("boc") ||
            pkg.contains("pingan") || pkg.contains("spdb") || pkg.contains("ecitic") ||
            pkg.contains("cgb") || pkg.contains("cmbc")) {
            return "银行通知";
        }
        return null;
    }

    private boolean looksLikePayment(String pkg, String text) {
        if (containsAny(text, "支付失败", "付款失败", "扣款失败", "支付已取消", "待支付", "验证码", "校验码", "动态密码", "登录", "广告", "优惠券", "立减金", "签到", "红包封面")) {
            return false;
        }
        if ("com.tencent.mm".equals(pkg)) {
            return containsAny(
                text,
                "微信支付", "微信收款", "付款成功", "已支付", "支付成功",
                "支付：", "支付:", "付款：", "付款:",
                "扣费成功", "扣款成功", "收款到账", "转账已收款", "消费", "支出", "退款"
            );
        }
        return containsAny(
            text,
            "支付", "付款", "支出", "消费", "扣款", "扣费",
            "收款", "到账", "入账", "收入", "退款", "花呗", "转出", "转入"
        );
    }

    private boolean isIncomeText(String text) {
        return containsAny(text.replace("收款方", "").replace("收款人", ""), "收款", "到账", "入账", "收入", "退款", "退回", "转入", "工资", "奖金");
    }

    private boolean containsAny(String text, String... keywords) {
        for (String kw : keywords) {
            if (text.contains(kw)) return true;
        }
        return false;
    }

    private Double extractAmount(String pkg, String text) {
        Matcher m1 = AMOUNT_PATTERN_CURRENCY.matcher(text);
        if (m1.find()) {
            return parseAmountString(m1.group(1));
        }
        Matcher m2 = AMOUNT_PATTERN_YUAN.matcher(text);
        if (m2.find()) {
            return parseAmountString(m2.group(1));
        }
        Matcher m3 = AMOUNT_PATTERN_AFTER_KEYWORD.matcher(text);
        if (m3.find()) {
            return parseAmountString(m3.group(1));
        }
        if ("com.tencent.mm".equals(pkg) || "com.eg.android.AlipayGphone".equals(pkg) || "com.unionpay".equals(pkg)) {
            Matcher m4 = AMOUNT_PATTERN_DECIMAL_FALLBACK.matcher(text);
            if (m4.find()) {
                return parseAmountString(m4.group(1));
            }
        }
        return null;
    }

    private Double parseAmountString(String raw) {
        if (raw == null) return null;
        try {
            return Double.parseDouble(raw.replace(",", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String extractRemark(String title, String body, String sourceLabel) {
        String combined = (title + " " + body).trim();
        Matcher m = MERCHANT_PATTERN.matcher(combined);
        if (m.find()) {
            String candidate = m.group(1).trim();
            if (!candidate.isEmpty() && !candidate.equals("支付宝") && !candidate.equals("微信支付")) {
                return candidate;
            }
        }
        String cleaned = body.replaceAll("[\\r\\n]+", " ").trim();
        if (cleaned.isEmpty()) cleaned = title;
        if (cleaned.length() > 26) {
            cleaned = cleaned.substring(0, 26) + "…";
        }
        return cleaned.isEmpty() ? (sourceLabel + "消费") : cleaned;
    }

    public static synchronized void appendDebugLog(Context context, String source, String rawText, String result) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        try {
            JSONArray existing = new JSONArray(prefs.getString(KEY_DEBUG_LOGS, "[]"));
            JSONObject entry = new JSONObject();
            entry.put("time", new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(new Date()));
            entry.put("source", source);
            entry.put("text", rawText.length() > 80 ? rawText.substring(0, 80) : rawText);
            entry.put("result", result);

            JSONArray updated = new JSONArray();
            updated.put(entry);
            for (int i = 0; i < existing.length() && updated.length() < MAX_DEBUG_LOGS; i++) {
                updated.put(existing.get(i));
            }
            prefs.edit().putString(KEY_DEBUG_LOGS, updated.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public static synchronized void enqueuePending(Context context, JSONObject item) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        try {
            JSONArray existing = new JSONArray(prefs.getString(KEY_PENDING, "[]"));
            JSONArray updated = new JSONArray();
            updated.put(item);
            for (int i = 0; i < existing.length() && updated.length() < MAX_PENDING; i++) {
                updated.put(existing.get(i));
            }
            prefs.edit().putString(KEY_PENDING, updated.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private void showConfirmNotification(JSONObject item) {
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                return;
            }
        }
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "自动记账确认提醒",
                NotificationManager.IMPORTANCE_HIGH
            );
            channel.setDescription("识别到微信/支付宝付款后提示点击选卡入账");
            nm.createNotificationChannel(channel);
        }

        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("open_pending_confirm", true);

        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, (int) (System.currentTimeMillis() % 100000), intent, flags);

        String typeLabel = "income".equals(item.optString("type")) ? "收入" : "支出";
        String source = item.optString("source", "支付");
        String amtStr = String.format(Locale.US, "%.2f", item.optDouble("amount", 0.0));
        String remark = item.optString("remark", "");

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("识别到" + typeLabel + " ¥" + amtStr + "（" + source + "）")
            .setContentText("点击一键选卡入账 · " + remark)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi);

        nm.notify((int) (System.currentTimeMillis() % 100000), builder.build());
    }
}
