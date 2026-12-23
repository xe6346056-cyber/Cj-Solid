package com.cjjibon.livematrix;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;
import android.webkit.JavascriptInterface;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class SecurityBridge {
    private static final String TAG = "CjSolidSecurity";
    private static final String KEY_ALIAS = "cj_solid_security_pin";
    private static final String PREFERENCES = "cj_solid_security";
    private static final String ENCRYPTED_PIN = "encrypted_pin";
    private static final int GCM_TAG_BITS = 128;
    private final SharedPreferences preferences;
    private boolean authorized;

    SecurityBridge(Context context) {
        preferences = context.getApplicationContext()
                .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    @JavascriptInterface
    public synchronized String getState() {
        String stored = preferences.getString(ENCRYPTED_PIN, null);
        if (stored == null) return "setup";
        try {
            byte[] pin = decrypt(stored);
            boolean valid = isValidPin(pin);
            Arrays.fill(pin, (byte) 0);
            return valid ? "locked" : "error";
        } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
            Log.e(TAG, "Unable to read encrypted PIN", e);
            return "error";
        }
    }

    @JavascriptInterface
    public synchronized String createPin(String pin) {
        if (!isValidPin(pin)) return "invalid";
        if (preferences.contains(ENCRYPTED_PIN)) return "already_set";
        byte[] bytes = pin.getBytes(StandardCharsets.US_ASCII);
        try {
            if (!preferences.edit().putString(ENCRYPTED_PIN, encrypt(bytes)).commit()) {
                return "error";
            }
            authorized = true;
            return "ok";
        } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
            Log.e(TAG, "Unable to store encrypted PIN", e);
            return "error";
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    @JavascriptInterface
    public synchronized String verifyPin(String pin) {
        if (!isValidPin(pin)) return "invalid";
        String stored = preferences.getString(ENCRYPTED_PIN, null);
        if (stored == null) return "setup";
        byte[] supplied = pin.getBytes(StandardCharsets.US_ASCII);
        try {
            byte[] actual = decrypt(stored);
            boolean matches = MessageDigest.isEqual(actual, supplied);
            Arrays.fill(actual, (byte) 0);
            if (!matches) return "invalid";
            authorized = true;
            return "ok";
        } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
            Log.e(TAG, "Unable to verify encrypted PIN", e);
            return "error";
        } finally {
            Arrays.fill(supplied, (byte) 0);
        }
    }

    @JavascriptInterface
    public synchronized String changePin(String currentPin, String newPin) {
        if (!authorized) return "locked";
        if (!isValidPin(currentPin) || !isValidPin(newPin)) return "invalid";
        String stored = preferences.getString(ENCRYPTED_PIN, null);
        if (stored == null) return "setup";
        byte[] current = currentPin.getBytes(StandardCharsets.US_ASCII);
        byte[] replacement = newPin.getBytes(StandardCharsets.US_ASCII);
        try {
            byte[] actual = decrypt(stored);
            boolean matches = MessageDigest.isEqual(actual, current);
            Arrays.fill(actual, (byte) 0);
            if (!matches) return "invalid";
            if (!preferences.edit().putString(ENCRYPTED_PIN, encrypt(replacement)).commit()) {
                return "error";
            }
            return "ok";
        } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
            Log.e(TAG, "Unable to change encrypted PIN", e);
            return "error";
        } finally {
            Arrays.fill(current, (byte) 0);
            Arrays.fill(replacement, (byte) 0);
        }
    }

    @JavascriptInterface
    public synchronized String removePin() {
        if (!authorized) return "locked";
        if (!preferences.edit().remove(ENCRYPTED_PIN).commit()) return "error";
        authorized = false;
        try {
            KeyStore keyStore = getKeyStore();
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS);
            return "ok";
        } catch (GeneralSecurityException | IOException e) {
            Log.e(TAG, "PIN removed but unused Keystore key could not be deleted", e);
            return "error";
        }
    }

    @JavascriptInterface
    public synchronized boolean isAuthorized() {
        return authorized;
    }

    @JavascriptInterface
    public synchronized void lock() {
        authorized = false;
    }

    private static boolean isValidPin(String pin) {
        return pin != null && pin.matches("[0-9]{4}|[0-9]{6}");
    }

    private static boolean isValidPin(byte[] pin) {
        if (pin.length != 4 && pin.length != 6) return false;
        for (byte digit : pin) {
            if (digit < '0' || digit > '9') return false;
        }
        return true;
    }

    private String encrypt(byte[] plaintext) throws GeneralSecurityException, IOException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
        byte[] iv = cipher.getIV();
        byte[] ciphertext = cipher.doFinal(plaintext);
        return Base64.encodeToString(iv, Base64.NO_WRAP) + "."
                + Base64.encodeToString(ciphertext, Base64.NO_WRAP);
    }

    private byte[] decrypt(String stored) throws GeneralSecurityException, IOException {
        String[] parts = stored.split("\\.", -1);
        if (parts.length != 2) throw new IllegalArgumentException("Invalid encrypted PIN record");
        byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
        byte[] ciphertext = Base64.decode(parts[1], Base64.NO_WRAP);
        if (iv.length != 12) throw new IllegalArgumentException("Invalid encrypted PIN IV");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getExistingKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(ciphertext);
    }

    private SecretKey getExistingKey() throws GeneralSecurityException, IOException {
        Key key = getKeyStore().getKey(KEY_ALIAS, null);
        if (!(key instanceof SecretKey)) {
            throw new GeneralSecurityException("Android Keystore PIN key is missing");
        }
        return (SecretKey) key;
    }

    private SecretKey getOrCreateKey() throws GeneralSecurityException, IOException {
        KeyStore keyStore = getKeyStore();
        Key existing = keyStore.getKey(KEY_ALIAS, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;

        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    private static KeyStore getKeyStore() throws GeneralSecurityException, IOException {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        return keyStore;
    }
}
