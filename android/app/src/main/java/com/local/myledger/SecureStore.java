package com.local.myledger;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;

final class SecureStore {
    private static final String ALIAS = "myledger.storage.v1";
    private static final String PREFIX = "sealed.";
    private static final String MODE = "AES/GCM/NoPadding";

    private static SecretKey key(boolean create) throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return (SecretKey) ks.getKey(ALIAS, null);
        if (!create) throw new IllegalStateException("Missing ledger key");
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build());
        return gen.generateKey();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PaymentNotificationListener.PREFS_NAME, Context.MODE_PRIVATE);
    }

    static synchronized String read(Context ctx, String name, String fallback) throws Exception {
        SharedPreferences p = prefs(ctx);
        String sealed = p.getString(PREFIX + name, null);
        if (sealed == null) {
            if (!p.contains(name)) return fallback;
            // Old diagnostics could contain message text. Discard them instead of migrating it.
            String value = name.equals(PaymentNotificationListener.KEY_DEBUG_LOGS)
                ? "[]" : p.getString(name, fallback);
            new JSONArray(value);
            write(ctx, name, value);
            return value;
        }
        String[] parts = sealed.split(":", 2);
        Cipher cipher = Cipher.getInstance(MODE);
        cipher.init(Cipher.DECRYPT_MODE, key(false),
            new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }

    static synchronized void write(Context ctx, String name, String value) throws Exception {
        SharedPreferences p = prefs(ctx);
        Cipher cipher = Cipher.getInstance(MODE);
        boolean first = !p.contains(PREFIX + "ledger") && !p.contains(PREFIX + PaymentNotificationListener.KEY_PENDING)
            && !p.contains(PREFIX + PaymentNotificationListener.KEY_DEBUG_LOGS);
        cipher.init(Cipher.ENCRYPT_MODE, key(first));
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        String sealed = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        if (!p.edit().putString(PREFIX + name, sealed).remove(name).commit())
            throw new java.io.IOException("Cannot persist encrypted ledger");
    }
}
