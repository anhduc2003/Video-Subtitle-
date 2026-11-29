package dev.videosub.vi.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * API keys at rest, encrypted with an AES-256-GCM key held in the Android Keystore.
 *
 * Only the ciphertext touches SharedPreferences; the key itself never leaves the Keystore and is not
 * backed up, so a restored backup yields no usable secret. Nothing here is ever logged, and the UI
 * only ever learns whether a key exists.
 */
class SecretStore(context: Context) {

    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun hasApiKey(): Boolean = preferences.contains(KEY_API_KEY)

    fun apiKey(): String {
        val stored = preferences.getString(KEY_API_KEY, null) ?: return ""
        return runCatching { decrypt(stored) }.getOrDefault("")
    }

    fun saveApiKey(value: String) {
        if (value.isBlank()) {
            preferences.edit().remove(KEY_API_KEY).apply()
            return
        }
        preferences.edit().putString(KEY_API_KEY, encrypt(value.trim())).apply()
    }

    fun clear() {
        preferences.edit().remove(KEY_API_KEY).apply()
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val cipherText = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return "${encode(cipher.iv)}:${encode(cipherText)}"
    }

    private fun decrypt(stored: String): String {
        val parts = stored.split(':')
        if (parts.size != 2) return ""
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val cipherText = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), javax.crypto.spec.GCMParameterSpec(128, iv))
        return String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "videosub_api_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PREFERENCES = "videosub_secrets"
        const val KEY_API_KEY = "api_key"
    }
}
