package `in`.evorez.vault.core.io

import `in`.evorez.vault.core.model.Vault

/**
 * Sandbox/no-Maven KDBX engine (Phase 4).
 *
 * The maintained Kotpass library is only resolvable through Gradle/Maven (CI),
 * so this build has no KDBX implementation and says so plainly instead of
 * shipping a hand-rolled one. See `core/src/kdbx` for the real engine.
 */
object KdbxEngine {

    val available: Boolean = false

    fun read(bytes: ByteArray, passphrase: String, keyFile: ByteArray?): Kdbx.ReadResult =
        Kdbx.ReadResult.Failure("KDBX support requires the Gradle build (Kotpass)")

    fun write(vault: Vault, passphrase: String, keyFile: ByteArray?): ByteArray? = null
}
