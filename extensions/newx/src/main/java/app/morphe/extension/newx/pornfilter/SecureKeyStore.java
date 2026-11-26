package app.morphe.extension.newx.pornfilter;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.util.Base64;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import app.morphe.extension.shared.Utils;

/**
 * Encrypted storage for the porn filter's API credentials. Values are sealed with AES-256-GCM
 * under a key held in the Android Keystore; only ciphertext is ever written to disk. Keys are
 * entered by the user in the filter's settings screen, never logged, and never committed into
 * the patch bundle.
 */
public final class SecureKeyStore {

    static final String KEY_GEMINI = "gemini_key";
    static final String KEY_CLOUDFLARE_TOKEN = "cloudflare_token";
    static final String KEY_CLOUDFLARE_ACCOUNT = "cloudflare_account";

    private static final String TAG = "NewXSecureKeyStore";
    private static final String PREFS_NAME = "newx_pornfilter_secure";
    private static final String KEYSTORE_ALIAS = "newx_pornfilter_master";
    private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
    private static final int GCM_TAG_BITS = 128;

    private static volatile SecureKeyStore instance;

    private SecureKeyStore() {
    }

    static SecureKeyStore shared() {
        SecureKeyStore local = instance;
        if (local != null) return local;
        synchronized (SecureKeyStore.class) {
            if (instance == null) instance = new SecureKeyStore();
            return instance;
        }
    }

    String get(String key) {
        SharedPreferences preferences = prefs();
        if (preferences == null) return null;
        String blob = preferences.getString(key, null);
        if (blob == null || blob.isEmpty()) return null;
        byte[] sealed = Base64.decode(blob, Base64.NO_WRAP);
        return unseal(sealed);
    }

    void put(String key, String value) {
        SharedPreferences preferences = prefs();
        if (preferences == null) return;
        if (value == null || value.trim().isEmpty()) {
            preferences.edit().remove(key).apply();
            return;
        }
        byte[] sealed = seal(value.trim().getBytes(StandardCharsets.UTF_8));
        if (sealed == null) return;
        preferences.edit()
                .putString(key, Base64.encodeToString(sealed, Base64.NO_WRAP))
                .apply();
    }

    private static SharedPreferences prefs() {
        Context context = Utils.getContext();
        if (context == null) return null;
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static SecretKey masterKey() {
        try {
            KeyStore keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER);
            keyStore.load(null);
            KeyStore.Entry entry = keyStore.getEntry(KEYSTORE_ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
            }
            KeyGenerator generator = KeyGenerator.getInstance("AES", KEYSTORE_PROVIDER);
            // Literal KeyProperties values (the compile-time android.jar stub lacks the
            // android.security.keystore.KeyProperties constants): PURPOSE_ENCRYPT | PURPOSE_DECRYPT,
            // BLOCK_MODE_GCM, ENCRYPTION_PADDING_NONE.
            generator.init(
                    new KeyGenParameterSpec.Builder(
                            KEYSTORE_ALIAS,
                            1 | 2)
                            .setBlockModes("GCM")
                            .setEncryptionPaddings("NoPadding")
                            .setKeySize(256)
                            .build());
            return generator.generateKey();
        } catch (Exception error) {
            Log.e(TAG, "master key unavailable", error);
            return null;
        }
    }

    private static byte[] seal(byte[] plain) {
        try {
            SecretKey key = masterKey();
            if (key == null) return null;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            byte[] ciphertext = cipher.doFinal(plain);
            byte[] sealed = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, sealed, 0, iv.length);
            System.arraycopy(ciphertext, 0, sealed, iv.length, ciphertext.length);
            return sealed;
        } catch (Exception error) {
            Log.e(TAG, "seal failed", error);
            return null;
        }
    }

    private static String unseal(byte[] sealed) {
        try {
            SecretKey key = masterKey();
            if (key == null || sealed.length < 13) return null;
            byte[] iv = new byte[12];
            System.arraycopy(sealed, 0, iv, 0, iv.length);
            byte[] ciphertext = new byte[sealed.length - iv.length];
            System.arraycopy(sealed, iv.length, ciphertext, 0, ciphertext.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plain = cipher.doFinal(ciphertext);
            return plain == null ? null : new String(plain, StandardCharsets.UTF_8);
        } catch (Exception error) {
            Log.e(TAG, "unseal failed", error);
            return null;
        }
    }
}
