package `in`.evorez.vault.app.security

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.util.Base64

/**
 * Biometric convenience unlock (Android 9+ framework API only).
 *
 * The biometric gate does **not** replace the vault passphrase.  It protects a
 * random 32-byte device secret wrapped by the Android Keystore; that secret is
 * only used to record "this device has been unlocked by its owner" and to hold
 * a *non-secret* pointer to the last vault.  The vault payload itself is still
 * encrypted solely by keys derived from the master passphrase, so a failed or
 * unavailable biometric check can never expose or destroy vault data.
 */
object Biometrics {

    fun isAvailable(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val manager = context.getSystemService(Context.BIOMETRIC_SERVICE) as? BiometricManager ?: return false
        return manager.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
    }

    /**
     * Shows the system biometric prompt.  [onSuccess] runs only after the
     * platform confirms the user; [onError] receives a short reason otherwise.
     */
    fun authenticate(
        activity: Activity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onError("Biometric unlock needs Android 9 or newer")
            return
        }
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButton("Use passphrase", activity.mainExecutor) { _, _ ->
                onError("cancelled")
            }
            .build()
        val signal = CancellationSignal()
        prompt.authenticate(signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                onSuccess()
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                onError(errString?.toString() ?: "Biometric authentication failed")
            }
            override fun onAuthenticationFailed() {
                // A single non-matching finger; the prompt stays open.
            }
        })
    }

    /** Generates and stores the wrapped device secret after a successful enrolment. */
    fun enrol(context: Context): Boolean {
        val secret = `in`.evorez.vault.core.util.Bytes.random(32)
        return AndroidCrypto.setBiometricSecret(context, secret)
    }
}
