package dev.openfold.app.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts OIDC tokens and configuration using an AES-256-GCM key backed by AndroidKeyStore.
 */
class SecureTokenStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun saveAuthConfig(config: AuthConfig) {
        writeEncrypted(KEY_AUTH_CONFIG, json.encodeToString(config))
    }

    fun loadAuthConfig(): AuthConfig? {
        val raw = readEncrypted(KEY_AUTH_CONFIG) ?: return null
        return runCatching { json.decodeFromString<AuthConfig>(raw) }.getOrNull()
    }

    fun saveTokenState(state: TokenState) {
        writeEncrypted(KEY_TOKEN_STATE, json.encodeToString(state))
    }

    fun loadTokenState(): TokenState? {
        val raw = readEncrypted(KEY_TOKEN_STATE) ?: return null
        return runCatching { json.decodeFromString<TokenState>(raw) }.getOrNull()
    }

    fun savePendingAuth(pending: PendingAuthRequest) {
        writeEncrypted(KEY_PENDING_AUTH, json.encodeToString(pending))
    }

    fun loadPendingAuth(): PendingAuthRequest? {
        val raw = readEncrypted(KEY_PENDING_AUTH) ?: return null
        return runCatching { json.decodeFromString<PendingAuthRequest>(raw) }.getOrNull()
    }

    fun clearPendingAuth() {
        prefs.edit().remove(KEY_PENDING_AUTH).apply()
    }

    fun clearAll() {
        prefs.edit()
            .remove(KEY_TOKEN_STATE)
            .remove(KEY_PENDING_AUTH)
            .apply()
    }

    fun clearConfigAndTokens() {
        prefs.edit().clear().apply()
    }

    private fun writeEncrypted(key: String, plaintext: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        val encoded = Base64.encodeToString(combined, Base64.NO_WRAP)
        prefs.edit().putString(key, encoded).apply()
    }

    private fun readEncrypted(key: String): String? {
        val encoded = prefs.getString(key, null) ?: return null
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 2) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (combined.size <= 1 + ivLen) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "openfold_aes_gcm_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFS_NAME = "openfold_secure_prefs"
        private const val KEY_AUTH_CONFIG = "auth_config"
        private const val KEY_TOKEN_STATE = "token_state"
        private const val KEY_PENDING_AUTH = "pending_auth"
    }
}
