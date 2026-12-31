package `in`.evorez.vault.app.security

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.util.Base64
import `in`.evorez.vault.core.format.VaultCodec

/**
 * Biometric convenience unlock — the *gate* layer.
 *
 * Shows the platform [BiometricPrompt] bound to a Keystore [javax.crypto.Cipher]
 * (a [BiometricPrompt.CryptoObject]) so the auth-required key only releases the
 * wrapped session keys after the user has authenticated.
 *
 * The gate is optional: every failure path simply reports "use your
 * passphrase".  Vault data is never touched or deleted here.
 */
object BiometricGate {

    /** True when a platform biometric prompt can be shown on this device. */
    fun isAvailable(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val manager = context.getSystemService(Context.BIOMETRIC_SERVICE) as? BiometricManager ?: return false
        return try {
            manager.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        } catch (t: Throwable) {
            false
        }
    }

    /** True when an envelope exists for [vaultId] and biometrics are available. */
    fun canUnlock(context: Context, vaultId: String): Boolean =
        isAvailable(context) &&
            AndroidCrypto.hasBiometricEnvelope(context) &&
            AndroidCrypto.envelopeVaultId(context) == vaultId &&
            AndroidCrypto.hasBiometricEnvelopeKey()

    /**
     * Wraps [keys] for [vaultId] behind a biometric prompt.  [onDone] runs with
     * true only after the Keystore has produced ciphertext *and* the prompt
     * confirmed the user.
     */
    fun enrol(
        activity: Activity,
        vaultId: String,
        keys: VaultCodec.SessionKeys,
        onDone: (Boolean, String?) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onDone(false, "Biometric unlock needs Android 9 or newer")
            return
        }
        if (!isAvailable(activity)) {
            onDone(false, "No biometric sensor is enrolled on this device")
            return
        }
        val cipher = AndroidCrypto.beginBiometricEnvelopeEncrypt()
        if (cipher == null) {
            onDone(false, "The hardware key is unavailable")
            return
        }
        val payload = BiometricEnvelope.pack(vaultId, keys)
        val aad = aadFor(vaultId)
        try {
            cipher.updateAAD(aad)
        } catch (t: Throwable) {
            wipe(payload)
            onDone(false, "Could not bind the envelope to this vault")
            return
        }
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle("Enable biometric unlock")
            .setSubtitle("Confirm it is you to protect this vault's unlock key")
            .setNegativeButton("Cancel", activity.mainExecutor) { _, _ ->
                wipe(payload)
                onDone(false, "Cancelled")
            }
            .build()
        val signal = CancellationSignal()
        prompt.authenticate(
            signal,
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    try {
                        val wrapped = cipher.doFinal(payload)
                        val ok = AndroidCrypto.storeBiometricEnvelope(activity, vaultId, cipher.iv, wrapped)
                        onDone(ok, if (ok) null else "Could not save the envelope")
                    } catch (t: Throwable) {
                        onDone(false, "Could not wrap the unlock key")
                    } finally {
                        wipe(payload)
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    wipe(payload)
                    onDone(false, errString?.toString() ?: "Biometric enrolment cancelled")
                }

                override fun onAuthenticationFailed() {
                    // Non-matching finger: the prompt stays open.
                }
            }
        )
    }

    /**
     * Asks the platform to release the wrapped session keys for [vaultId].
     * [onKeys] receives verified key material; any tampering, a changed
     * biometric enrolment or a cleared Keystore key results in [onFailed].
     */
    fun unlock(
        activity: Activity,
        vaultId: String,
        onKeys: (VaultCodec.SessionKeys) -> Unit,
        onFailed: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onFailed("Biometric unlock needs Android 9 or newer")
            return
        }
        if (!canUnlock(activity, vaultId)) {
            onFailed("Biometric unlock is not set up for this vault")
            return
        }
        val iv = AndroidCrypto.envelopeIv(activity)
        val wrapped = AndroidCrypto.envelopeWrapped(activity)
        if (iv == null || wrapped == null) {
            onFailed("The biometric envelope is incomplete")
            return
        }
        val cipher = AndroidCrypto.beginBiometricEnvelopeDecrypt(iv)
        if (cipher == null) {
            onFailed("The hardware key was invalidated. Unlock with your passphrase.")
            return
        }
        try {
            cipher.updateAAD(aadFor(vaultId))
        } catch (t: Throwable) {
            onFailed("The envelope does not match this vault")
            return
        }
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle("Unlock Evorez Vault")
            .setSubtitle("Confirm it is you to release this vault's unlock key")
            .setNegativeButton("Use passphrase", activity.mainExecutor) { _, _ ->
                onFailed("Use your passphrase")
            }
            .build()
        val signal = CancellationSignal()
        prompt.authenticate(
            signal,
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    var plain: ByteArray? = null
                    try {
                        plain = cipher.doFinal(wrapped)
                        val keys = plain?.let { BiometricEnvelope.unpack(it, vaultId) }
                        if (keys == null) {
                            onFailed("The biometric envelope is damaged")
                        } else {
                            onKeys(keys)
                        }
                    } catch (t: Throwable) {
                        // AEAD failure: wrapped bytes or AAD were changed, or the
                        // key was rotated (new biometric enrolment).
                        AndroidCrypto.clearBiometricEnvelope(activity)
                        onFailed("Biometric unlock expired. Unlock with your passphrase and enable it again.")
                    } finally {
                        if (plain != null) wipe(plain)
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    onFailed(errString?.toString() ?: "Biometric authentication failed")
                }

                override fun onAuthenticationFailed() {
                    // Non-matching finger: the prompt stays open.
                }
            }
        )
    }

    /**
     * Confirms the user is present and verified before the Credential Manager
     * provider signs an assertion or registers a passkey (Phase 3B user
     * verification).
     *
     *  - If a platform biometric prompt is available it is shown, bound to no
     *    Keystore key (there is no vault-unlock key involved here — the vault is
     *    already open); success means the user genuinely authenticated.
     *  - If there is no biometric sensor but the device has a secure lock screen,
     *    the prompt falls back to the device credential.
     *  - If the device has neither, [onResult] is called with `false` for
     *    "verified" so the provider can still proceed (an unlocked vault with no
     *    screen lock is the user's own device posture) while reporting UV=0.
     *
     * Never leaks vault data: this only reports whether the user verified.
     */
    fun confirmUser(
        activity: Activity,
        title: String,
        subtitle: String,
        onResult: (verified: Boolean) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onResult(false)
            return
        }
        val keyguard = activity.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        val deviceSecure = keyguard?.isDeviceSecure == true
        if (!isAvailable(activity) && !deviceSecure) {
            onResult(false)
            return
        }
        val biometricsAvailable = isAvailable(activity)
        val builder = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle(subtitle)
        if (!biometricsAvailable && deviceSecure && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // No biometric sensor: fall back to the device credential. The
            // platform rejects a negative button combined with device-credential
            // mode, so none is added here.
            builder.setDeviceCredentialAllowed(true)
        } else {
            builder.setNegativeButton("Cancel", activity.mainExecutor) { _, _ -> onResult(false) }
        }
        val prompt = builder.build()
        val signal = CancellationSignal()
        prompt.authenticate(
            signal,
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    onResult(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    onResult(false)
                }

                override fun onAuthenticationFailed() {
                    // Non-matching finger: the prompt stays open.
                }
            }
        )
    }

    private fun aadFor(vaultId: String): ByteArray =
        ("evorez.biometric.envelope.v1:" + vaultId).toByteArray(Charsets.UTF_8)

    private fun wipe(bytes: ByteArray) {
        java.util.Arrays.fill(bytes, 0)
    }
}
