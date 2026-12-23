package com.example.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class BackendCredentials(
    val serverUrl: String = "",
    val apiToken: String = "",
    val allowLocalhostHttp: Boolean = true,
)

/**
 * Encrypts backend Bearer tokens using AndroidKeyStore AES-256-GCM.
 * Automatically removes any legacy plaintext token key on load/save.
 */
class KeystoreCredentialStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): BackendCredentials {
        // Purge any legacy plaintext token keys
        if (prefs.contains(LEGACY_TOKEN_KEY)) {
            prefs.edit().remove(LEGACY_TOKEN_KEY).apply()
        }
        val url = prefs.getString(KEY_SERVER_URL, "").orEmpty()
        val allowLocal = prefs.getBoolean(KEY_ALLOW_LOCALHOST, true)
        val encB64 = prefs.getString(KEY_TOKEN_ENC, null)
        val ivB64 = prefs.getString(KEY_TOKEN_IV, null)
        val token = if (!encB64.isNullOrBlank() && !ivB64.isNullOrBlank()) {
            runCatching { decrypt(encB64, ivB64) }.getOrDefault("")
        } else {
            ""
        }
        return BackendCredentials(url, token, allowLocal)
    }

    fun save(creds: BackendCredentials): Result<Unit> = runCatching {
        val editor = prefs.edit()
            .remove(LEGACY_TOKEN_KEY)
            .putString(KEY_SERVER_URL, creds.serverUrl.trim().trimEnd('/'))
            .putBoolean(KEY_ALLOW_LOCALHOST, creds.allowLocalhostHttp)

        if (creds.apiToken.isBlank()) {
            editor.remove(KEY_TOKEN_ENC).remove(KEY_TOKEN_IV)
        } else {
            val (encB64, ivB64) = encrypt(creds.apiToken)
            editor.putString(KEY_TOKEN_ENC, encB64).putString(KEY_TOKEN_IV, ivB64)
        }
        editor.apply()
    }

    fun clearToken() {
        prefs.edit()
            .remove(KEY_TOKEN_ENC)
            .remove(KEY_TOKEN_IV)
            .remove(LEGACY_TOKEN_KEY)
            .apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    private fun encrypt(plaintext: String): Pair<String, String> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        return Base64.encodeToString(ct, Base64.NO_WRAP) to Base64.encodeToString(iv, Base64.NO_WRAP)
    }

    private fun decrypt(encB64: String, ivB64: String): String {
        val ct = Base64.decode(encB64, Base64.NO_WRAP)
        val iv = Base64.decode(ivB64, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    companion object {
        const val PREFS_NAME = "novartis_secure_creds"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "novartis_ml_api_token_aes"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_TOKEN_ENC = "api_token_enc"
        private const val KEY_TOKEN_IV = "api_token_iv"
        private const val KEY_ALLOW_LOCALHOST = "allow_localhost_http"
        private const val LEGACY_TOKEN_KEY = "api_token"
    }
}
