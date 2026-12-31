package `in`.evorez.vault.app.credentials

import `in`.evorez.vault.core.format.VaultCodec

/**
 * Hands the unlocked session keys to in-process background components (the
 * credential provider) so they can persist a passkey registration or signature
 * counter update without re-prompting for the passphrase.
 *
 * This holds the same key material the Activity already holds in memory; it is
 * published on unlock and cleared (and wiped) on every lock path, exactly like
 * `AutofillSessionCache`. Nothing is written to disk here.
 */
object SessionKeyCache {

    @Volatile
    private var vaultId: String? = null

    @Volatile
    private var keys: VaultCodec.SessionKeys? = null

    fun publish(id: String, current: VaultCodec.SessionKeys) {
        vaultId = id
        keys = current
    }

    fun keysFor(id: String): VaultCodec.SessionKeys? = if (vaultId == id) keys else null

    fun clear() {
        vaultId = null
        keys = null
    }
}
