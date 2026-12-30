package `in`.evorez.vault.app.security

import android.content.Context
import `in`.evorez.vault.core.format.VaultCodec

/**
 * Process-wide "the user has authenticated on this device recently" signal.
 *
 * It exists so that background components (the [AutofillService], optionally a
 * future Quick Settings tile) can offer credentials only while the vault is
 * actually unlocked in the app — and so they can refuse to read anything once
 * the session has been locked, auto-locked or background-locked.
 *
 * It stores **no keys and no passphrases**. Only the active vault id and the
 * monotonic deadline after which the signal expires. Unlocking the vault from
 * the UI publishes the deadline; locking, backgrounding or auto-lock clears it.
 * Even with a forged deadline an attacker gains nothing: the vault file is
 * still encrypted with the passphrase-derived key.
 */
object DeviceSession {

    private const val PREFS = "evorez.session"
    private const val KEY_VAULT = "active_vault_id"
    private const val KEY_EXPIRES_AT = "unlocked_until_elapsed"
    private const val KEY_HARDWARE = "keystore_hardware_backed"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun publishUnlocked(context: Context, vaultId: String, hardwareBacked: Boolean) {
        prefs(context).edit()
            .putString(KEY_VAULT, vaultId)
            .putLong(KEY_EXPIRES_AT, System.currentTimeMillis() + MAX_SIGNAL_MILLIS)
            .putBoolean(KEY_HARDWARE, hardwareBacked)
            .commit()
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().commit()
    }

    /** Returns the active vault id while the unlock signal is still valid, else null. */
    fun activeVaultId(context: Context): String? {
        val p = prefs(context)
        val id = p.getString(KEY_VAULT, null) ?: return null
        val expires = p.getLong(KEY_EXPIRES_AT, 0L)
        if (expires <= System.currentTimeMillis()) {
            clear(context)
            return null
        }
        return id
    }

    fun isHardwareBacked(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HARDWARE, false)

    /**
     * Hard upper bound on how long the "unlocked" signal is honoured. The app's
     * own auto-lock timer is usually much shorter and clears the signal first;
     * this cap only bounds the damage if the app process died without clearing.
     */
    const val MAX_SIGNAL_MILLIS: Long = 30L * 60L * 1000L
}
