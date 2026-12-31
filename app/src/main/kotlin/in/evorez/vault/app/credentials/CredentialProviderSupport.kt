package `in`.evorez.vault.app.credentials

import android.content.Context
import `in`.evorez.vault.app.autofill.AutofillSessionCache
import `in`.evorez.vault.app.security.DeviceSession
import `in`.evorez.vault.core.model.Vault

/**
 * Shared state for the Android Credential Manager provider (Phase 3B).
 *
 * The provider only ever answers while the vault is unlocked in the app
 * process: it reads the same [DeviceSession] signal and in-memory
 * [AutofillSessionCache] the AutofillService uses. Nothing here persists a
 * secret, derives a key or reads the vault file directly.
 */
object CredentialProviderSupport {

    /** The unlocked, in-memory vault, or null when the app session is locked. */
    fun unlockedVault(context: Context): Pair<String, Vault>? {
        val id = DeviceSession.activeVaultId(context.applicationContext) ?: return null
        val vault = AutofillSessionCache.vaultFor(id) ?: return null
        return id to vault
    }

    /** True when the provider may answer credential requests right now. */
    fun isUnlocked(context: Context): Boolean = unlockedVault(context) != null

    /**
     * Persist an updated vault after a passkey registration or assertion, using
     * the session keys the app holds in memory. Returns true on success; on
     * failure the caller must report an error to the system rather than claim
     * the credential was saved.
     */
    fun persist(context: Context, vaultId: String, updated: Vault): Boolean {
        val keys = SessionKeyCache.keysFor(vaultId) ?: return false
        val store = `in`.evorez.vault.app.data.VaultStore(context.applicationContext)
        val ok = store.saveWithKeys(updated.copy(modifiedAt = System.currentTimeMillis()), keys)
        if (ok) AutofillSessionCache.refresh(updated)
        return ok
    }
}
