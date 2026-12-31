package `in`.evorez.vault.core.io

import `in`.evorez.vault.core.model.Vault

/**
 * KDBX (KeePass 2.x) interoperability (Phase 4).
 *
 * Two implementations back this API, selected by the build:
 *  - **Gradle / CI build** (`core/src/kdbx`): [KdbxEngine] delegates to the
 *    maintained Kotpass library (`app.keemobile:kotpass`), which implements
 *    KDBX 3.x/4.x including Argon2 and AES-KDF. All cryptography is that
 *    library's; nothing is hand-rolled here.
 *  - **Sandbox build** (`core/src/builtin`): no Maven, so the engine reports
 *    unavailable. The rest of the app degrades cleanly ("KDBX import needs a
 *    Gradle build").
 *
 * This object is the format-neutral façade: it converts between an EVRX [Vault]
 * and a KDBX database through a small neutral representation, so the mapping
 * logic is testable without the library.
 */
object Kdbx {

    /** Whether a KDBX implementation is compiled into this build. */
    val available: Boolean get() = KdbxEngine.available

    /** Outcome of reading a KDBX database. */
    sealed class ReadResult {
        data class Success(val summary: Summary, val vault: Vault) : ReadResult()
        data class Failure(val reason: String) : ReadResult()
    }

    /** Non-secret summary of a KDBX database (shown in a preview before import). */
    data class Summary(
        val format: String,
        val entryCount: Int,
        val groupCount: Int
    )

    /**
     * Reads a KDBX database into a [Vault]. The caller supplies the passphrase
     * and optional key file; any wrong-passphrase / corrupt-file condition is a
     * [ReadResult.Failure], never an exception and never a partial vault.
     */
    fun read(bytes: ByteArray, passphrase: String, keyFile: ByteArray? = null): ReadResult =
        KdbxEngine.read(bytes, passphrase, keyFile)

    /**
     * Writes [vault] to KDBX bytes protected by [passphrase]. Used for export
     * round-trip testing and user export to KeePass/KeePassXC/KeePassDX.
     */
    fun write(vault: Vault, passphrase: String, keyFile: ByteArray? = null): ByteArray? =
        KdbxEngine.write(vault, passphrase, keyFile)

    /**
     * Maps the neutral records in a [Kdbx.Database] to a [Vault] and back.
     * Exposed for tests and for the in-app preview.
     */
    fun vaultFromDatabase(db: Database, vaultName: String): Vault =
        KdbxMapping.vaultFrom(db, vaultName)

    fun databaseFromVault(vault: Vault): Database =
        KdbxMapping.databaseFrom(vault)

    /** Neutral representation of a KDBX database (no library types leak out). */
    data class Database(
        val entries: List<Entry>,
        val groups: List<String>,
        val recycleBin: String?
    )

    data class Entry(
        val title: String,
        val username: String,
        val password: String,
        val url: String,
        val notes: String,
        val group: String?,
        val totp: String?,
        val tags: List<String>
    )
}
