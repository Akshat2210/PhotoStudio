package com.gurukripa.photostudio;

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

final class SecureSettings {
    private static final String ALIAS = "photo_studio_api_key";
    private final SharedPreferences prefs;
    SecureSettings(Context context) { prefs = context.getSharedPreferences("server", Context.MODE_PRIVATE); }
    String url() { return prefs.getString("url", ""); }
    void save(String url, String token) throws Exception {
        java.net.URI address;
        try { address = new java.net.URI(url); } catch (Exception e) { throw new IllegalArgumentException("Enter a valid HTTPS server address."); }
        if (!"https".equalsIgnoreCase(address.getScheme()) || address.getHost() == null || address.getUserInfo() != null
                || address.getQuery() != null || address.getFragment() != null || address.getPort() > 65535
                || (address.getPath() != null && !address.getPath().isEmpty() && !"/".equals(address.getPath())))
            throw new IllegalArgumentException("Use an HTTPS server address without credentials, query or path.");
        if (!token.matches("[\\x21-\\x7e]{32,}")) throw new IllegalArgumentException("The API token must contain at least 32 visible ASCII characters without spaces.");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] encrypted = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
        if (!prefs.edit().putString("url", "https://" + address.getRawAuthority())
                .putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .putString("token", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit())
            throw new IllegalStateException("Could not save server settings.");
    }
    String token() throws Exception {
        String value = prefs.getString("token", ""), iv = prefs.getString("iv", "");
        if (value.isEmpty() || iv.isEmpty()) return "";
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(value, Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }
    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            generator.generateKey();
        }
        return (SecretKey) store.getKey(ALIAS, null);
    }
}
