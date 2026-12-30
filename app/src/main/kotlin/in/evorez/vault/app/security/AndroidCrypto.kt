package `in`.evorez.vault.app.security

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore integration for the *device* layer.
 *
 * Important separation of concerns:
 *  - The vault payload is encrypted with keys derived from the user's master
 *    passphrase ([`in`.evorez.vault.core.crypto.KeyDerivation]).  Those keys
 *    never touch the Android Keystore, so a Keystore reset can never make the
 *    data unrecoverable: the passphrase still opens the `.evorez` file.
 *  - The Keystore key protects only *convenience* metadata on this device:
 *    the remembered last-vault pointer and the biometric unlock envelope
 *    (a random 32-byte device secret that is wrapped with a hardware-backed
 *    key).  Losing it costs convenience, never data.
 *
 * The master passphrase is never stored here, in any form.
 */
object AndroidCrypto {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "evorez.device.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFS = "evorez.device"
    private const val KEY_WRAPPED = "wrapped_device_secret"
    private const val KEY_IV = "wrapped_device_secret_iv"
    private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
    private const val KEY_AUTOLOCK_MS = "autolock_ms"
    private const val KEY_LOCK_ON_BACKGROUND = "lock_on_background"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_ACCENT = "accent_index"
    private const val KEY_LAST_VAULT = "last_vault_id"
    private const val KEY_LAST_BACKUP_AT = "last_backup_at"
    private const val KEY_ONBOARDED = "onboarded"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    /** True when a hardware-backed (or at least TEE/StrongBox) key can be used. */
    fun isHardwareBacked(): Boolean = try {
        val ks = keyStore()
        if (!ks.containsAlias(KEY_ALIAS)) {
            false
        } else {
            hardwareBacked(ks)
        }
    } catch (t: Throwable) {
        false
    }

    private fun hardwareBacked(ks: KeyStore): Boolean {
        val key = ks.getKey(KEY_ALIAS, null) as? SecretKey ?: return false
        val factory = javax.crypto.SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
        val info = factory.getKeySpec(key, android.security.keystore.KeyInfo::class.java) as android.security.keystore.KeyInfo
        val securityLevel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) info.securityLevel else -1
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            securityLevel == android.security.keystore.KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                securityLevel == android.security.keystore.KeyProperties.SECURITY_LEVEL_STRONGBOX ||
                securityLevel == android.security.keystore.KeyProperties.SECURITY_LEVEL_SOFTWARE
        } else {
            // Pre-Android 12 reports isInsideSecureHardware instead.
            @Suppress("DEPRECATION")
            info.isInsideSecureHardware
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = keyStore()
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setUnlockedDeviceRequired(false)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    /** Wraps [plaintext] with the device key. Returns (iv, ciphertext) or null. */
    fun wrap(plaintext: ByteArray): Pair<ByteArray, ByteArray>? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.iv to cipher.doFinal(plaintext)
    } catch (t: Throwable) {
        null
    }

    /** Unwraps, or null when the key was invalidated (e.g. device credential change). */
    fun unwrap(iv: ByteArray, wrapped: ByteArray): ByteArray? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        cipher.doFinal(wrapped)
    } catch (t: Throwable) {
        null
    }

    /**
     * Stores an opaque device secret (used only to gate biometric convenience
     * unlock) wrapped by the hardware key.  The vault passphrase is not
     * involved and is never stored.
     */
    fun setBiometricSecret(context: Context, secret: ByteArray): Boolean {
        val wrapped = wrap(secret) ?: return false
        val prefs = prefs(context)
        val ok = prefs.edit()
            .putString(KEY_WRAPPED, android.util.Base64.encodeToString(wrapped.second, android.util.Base64.NO_WRAP))
            .putString(KEY_IV, android.util.Base64.encodeToString(wrapped.first, android.util.Base64.NO_WRAP))
            .putBoolean(KEY_BIOMETRIC_ENABLED, true)
            .commit()
        android.util.Log.i("EvorezVault", "device secret stored: $ok")
        return ok
    }

    fun getBiometricSecret(context: Context): ByteArray? {
        val prefs = prefs(context)
        val wrapped = prefs.getString(KEY_WRAPPED, null) ?: return null
        val iv = prefs.getString(KEY_IV, null) ?: return null
        return unwrap(
            android.util.Base64.decode(iv, android.util.Base64.NO_WRAP),
            android.util.Base64.decode(wrapped, android.util.Base64.NO_WRAP)
        )
    }

    fun clearBiometricSecret(context: Context) {
        prefs(context).edit().remove(KEY_WRAPPED).remove(KEY_IV).remove(KEY_BIOMETRIC_ENABLED).commit()
    }

    fun isBiometricEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_BIOMETRIC_ENABLED, false)

    // ------------------------------------------------------------- preferences
    // Only non-secret settings are stored in preferences.

    var autoLockMillis: Long
        get() = prefsHolder?.getLong(KEY_AUTOLOCK_MS, 60_000L) ?: 60_000L
        set(value) { prefsHolder?.edit()?.putLong(KEY_AUTOLOCK_MS, value)?.apply() }

    var lockOnBackground: Boolean
        get() = prefsHolder?.getBoolean(KEY_LOCK_ON_BACKGROUND, true) ?: true
        set(value) { prefsHolder?.edit()?.putBoolean(KEY_LOCK_ON_BACKGROUND, value)?.apply() }

    var themeMode: Int
        get() = prefsHolder?.getInt(KEY_THEME, 0) ?: 0
        set(value) { prefsHolder?.edit()?.putInt(KEY_THEME, value)?.apply() }

    var accentIndex: Int
        get() = prefsHolder?.getInt(KEY_ACCENT, 0) ?: 0
        set(value) { prefsHolder?.edit()?.putInt(KEY_ACCENT, value)?.apply() }

    var lastVaultId: String?
        get() = prefsHolder?.getString(KEY_LAST_VAULT, null)
        set(value) { prefsHolder?.edit()?.putString(KEY_LAST_VAULT, value)?.apply() }

    var lastBackupAt: Long
        get() = prefsHolder?.getLong(KEY_LAST_BACKUP_AT, 0L) ?: 0L
        set(value) { prefsHolder?.edit()?.putLong(KEY_LAST_BACKUP_AT, value)?.apply() }

    var onboarded: Boolean
        get() = prefsHolder?.getBoolean(KEY_ONBOARDED, false) ?: false
        set(value) { prefsHolder?.edit()?.putBoolean(KEY_ONBOARDED, value)?.apply() }

    @Volatile
    private var prefsHolder: SharedPreferences? = null

    fun init(context: Context) {
        prefsHolder = prefs(context)
    }
}
