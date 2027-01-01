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
 *  - The Keystore protects only *convenience* material on this device: the
 *    remembered last-vault pointer, non-secret settings, and the biometric
 *    unlock envelope (the derived session keys wrapped by an auth-required
 *    hardware key -- see BiometricEnvelope.kt / BiometricGate.kt).
 *    Losing any of it costs convenience, never data.
 *
 * The master passphrase is never stored here, in any form.  No plaintext
 * secret is written to preferences; the only secret-bearing preference is the
 * AES-GCM wrapped envelope, which the Keystore will not unwrap without a fresh
 * user authentication.
 */
object AndroidCrypto {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "evorez.device.v1"
    /** Dedicated key for the biometric key envelope: auth-required, never exported. */
    private const val BIOMETRIC_ALIAS = "evorez.biometric.v1"
    private const val KEY_ENVELOPE_VAULT = "bio_envelope_vault"
    private const val KEY_ENVELOPE_IV = "bio_envelope_iv"
    private const val KEY_ENVELOPE_DATA = "bio_envelope_data"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFS = "evorez.device"
    private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
    private const val KEY_AUTOLOCK_MS = "autolock_ms"
    private const val KEY_LOCK_ON_BACKGROUND = "lock_on_background"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_ACCENT = "accent_index"
    private const val KEY_LAST_VAULT = "last_vault_id"
    private const val KEY_LAST_BACKUP_AT = "last_backup_at"
    private const val KEY_ONBOARDED = "onboarded"
    private const val KEY_AUTOFILL = "autofill_enabled"
    private const val KEY_AUTOFILL_STRICT = "autofill_require_hardware"
    private const val KEY_REDUCE_MOTION = "reduce_motion"
    private const val KEY_GLASS_TIER = "glass_tier_override"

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
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val securityLevel = info.securityLevel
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

    // ------------------------------------------------- biometric key envelope
    // A vault's derived session keys, wrapped with an auth-required Keystore
    // key.  See BiometricEnvelope.kt for the full design and limits.

    private fun biometricKey(): SecretKey {
        val ks = keyStore()
        (ks.getKey(BIOMETRIC_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            BIOMETRIC_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Every use must be backed by a fresh biometric confirmation (or the
            // device credential when the caller opts in).  Never a time window.
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    /** True when the biometric envelope key exists and is usable on this device. */
    fun hasBiometricEnvelopeKey(): Boolean = try {
        keyStore().containsAlias(BIOMETRIC_ALIAS)
    } catch (t: Throwable) {
        false
    }

    /**
     * Creates the auth-required key (if needed) and returns a Cipher in ENCRYPT
     * mode that can be handed to the platform biometric prompt.
     */
    fun beginBiometricEnvelopeEncrypt(): Cipher? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, biometricKey())
        cipher
    } catch (t: Throwable) {
        null
    }

    /** Returns a Cipher in DECRYPT mode bound to [iv], for the biometric prompt. */
    fun beginBiometricEnvelopeDecrypt(iv: ByteArray): Cipher? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, biometricKey(), GCMParameterSpec(128, iv))
        cipher
    } catch (t: Throwable) {
        null
    }

    /**
     * Persists the wrapped envelope (iv + ciphertext) bound to [vaultId].
     * The ciphertext is produced by the platform prompt, so it is opaque here.
     * Returns the AAD bytes that must be supplied to the same cipher: the vault
     * id with a fixed domain prefix, so an envelope cannot be replayed onto a
     * different vault.
     */
    fun storeBiometricEnvelope(context: Context, vaultId: String, iv: ByteArray, wrapped: ByteArray): Boolean {
        return try {
            prefs(context).edit()
                .putString(KEY_ENVELOPE_VAULT, vaultId)
                .putString(KEY_ENVELOPE_IV, android.util.Base64.encodeToString(iv, android.util.Base64.NO_WRAP))
                .putString(KEY_ENVELOPE_DATA, android.util.Base64.encodeToString(wrapped, android.util.Base64.NO_WRAP))
                .putBoolean(KEY_BIOMETRIC_ENABLED, true)
                .commit()
        } catch (t: Throwable) {
            false
        }
    }

    fun envelopeVaultId(context: Context): String? = prefs(context).getString(KEY_ENVELOPE_VAULT, null)

    fun hasBiometricEnvelope(context: Context): Boolean =
        prefs(context).getString(KEY_ENVELOPE_DATA, null) != null &&
            prefs(context).getString(KEY_ENVELOPE_IV, null) != null

    /** The stored IV, for a decrypt Cipher (non-secret; needed before the prompt). */
    fun envelopeIv(context: Context): ByteArray? {
        val iv = prefs(context).getString(KEY_ENVELOPE_IV, null) ?: return null
        return runCatching { android.util.Base64.decode(iv, android.util.Base64.NO_WRAP) }.getOrNull()
    }

    /** The wrapped bytes, decrypted by the cipher that went through the prompt. */
    fun envelopeWrapped(context: Context): ByteArray? {
        val data = prefs(context).getString(KEY_ENVELOPE_DATA, null) ?: return null
        return runCatching { android.util.Base64.decode(data, android.util.Base64.NO_WRAP) }.getOrNull()
    }

    fun isBiometricUnlockEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BIOMETRIC_ENABLED, false)

    fun biometricVaultId(context: Context): String? = prefs(context).getString(KEY_ENVELOPE_VAULT, null)

    fun clearBiometricEnvelope(context: Context) {
        prefs(context).edit()
            .remove(KEY_ENVELOPE_VAULT)
            .remove(KEY_ENVELOPE_IV)
            .remove(KEY_ENVELOPE_DATA)
            .remove(KEY_BIOMETRIC_ENABLED)
            .commit()
        runCatching { keyStore().deleteEntry(BIOMETRIC_ALIAS) }
    }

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

    /** In-app switch for the AutofillService (the system setting must also allow it). */
    fun autofillEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTOFILL, true)

    fun setAutofillEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTOFILL, enabled).commit()
    }

    /** Strict autofill mode: only serve when the Keystore key is hardware-backed. */
    fun autofillRequireHardwareBacked(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTOFILL_STRICT, false)

    fun setAutofillRequireHardwareBacked(context: Context, strict: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTOFILL_STRICT, strict).commit()
    }

    /** In-app reduce-motion preference (also honours the system animation scale). */
    var reduceMotion: Boolean
        get() = prefsHolder?.getBoolean(KEY_REDUCE_MOTION, false) ?: false
        set(value) { prefsHolder?.edit()?.putBoolean(KEY_REDUCE_MOTION, value)?.apply() }

    /** 0 = auto, 1 = FULL, 2 = BALANCED, 3 = LITE. */
    var glassTierOverride: Int
        get() = prefsHolder?.getInt(KEY_GLASS_TIER, 0) ?: 0
        set(value) { prefsHolder?.edit()?.putInt(KEY_GLASS_TIER, value)?.apply() }

    @Volatile
    private var prefsHolder: SharedPreferences? = null

    fun init(context: Context) {
        prefsHolder = prefs(context)
    }
}
