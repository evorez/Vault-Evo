package `in`.evorez.vault.app.autofill

import `in`.evorez.vault.core.model.Vault

/**
 * Hands the currently unlocked, in-memory vault to the AutofillService.
 *
 * The UI publishes the live vault on unlock and clears it on lock/auto-lock/
 * background. Nothing is persisted: a background fill request can only be
 * answered while the app process is alive *and* the user has recently unlocked
 * the vault in the UI. The cache holds a reference only; it never writes to
 * disk and never exposes the passphrase or keys.
 */
object AutofillSessionCache {

    @Volatile
    private var vaultId: String? = null

    @Volatile
    private var vault: Vault? = null

    fun publish(id: String, current: Vault) {
        vaultId = id
        vault = current
    }

    /** Keeps the cached copy in step with edits made in the UI. */
    fun refresh(current: Vault) {
        if (vaultId == current.id) vault = current
    }

    fun vaultFor(id: String): Vault? = if (vaultId == id) vault else null

    fun clear() {
        vaultId = null
        vault = null
    }
}
