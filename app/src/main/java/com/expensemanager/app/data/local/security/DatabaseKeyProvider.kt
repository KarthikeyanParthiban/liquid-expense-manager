package com.expensemanager.app.data.local.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Supplies the SQLCipher passphrase for the Room database.
 *
 * A random 256-bit passphrase is generated once, encrypted with an AES-GCM key that lives in the
 * Android Keystore (never exportable), and the ciphertext is stored in private SharedPreferences.
 * The passphrase is hex-encoded so the same bytes can be used both by the Room open helper and by
 * SQL `ATTACH ... KEY '<passphrase>'` during the one-time plaintext → encrypted migration.
 */
class DatabaseKeyProvider(private val context: Context) {

    class KeyUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    fun hasStoredPassphrase(): Boolean = prefs.contains(PREF_WRAPPED_KEY)

    /** Returns the existing passphrase, or creates and stores a new one if none exists yet. */
    @Synchronized
    fun getOrCreatePassphrase(): String {
        val wrapped = prefs.getString(PREF_WRAPPED_KEY, null)
        if (wrapped != null) return unwrap(wrapped)

        val passphrase = generatePassphrase()
        prefs.edit().putString(PREF_WRAPPED_KEY, wrap(passphrase)).commit()
        return passphrase
    }

    /** Discards the stored passphrase and Keystore key. Only used when the DB is unrecoverable. */
    @Synchronized
    fun reset() {
        prefs.edit().remove(PREF_WRAPPED_KEY).commit()
        runCatching {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(KEY_ALIAS)
        }
    }

    private fun generatePassphrase(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun wrap(passphrase: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKeystoreKey())
        val ciphertext = cipher.doFinal(passphrase.toByteArray(Charsets.UTF_8))
        val out = cipher.iv + ciphertext
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun unwrap(stored: String): String {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val key = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
                ?: throw KeyUnavailableException("Keystore key missing")
            val data = Base64.decode(stored, Base64.NO_WRAP)
            val iv = data.copyOfRange(0, GCM_IV_BYTES)
            val ciphertext = data.copyOfRange(GCM_IV_BYTES, data.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (e: KeyUnavailableException) {
            throw e
        } catch (e: Exception) {
            throw KeyUnavailableException("Unable to decrypt database passphrase", e)
        }
    }

    private fun getOrCreateKeystoreKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val PREFS_NAME = "db_security"
        private const val PREF_WRAPPED_KEY = "wrapped_db_passphrase"
        private const val KEY_ALIAS = "lqd_database_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}
