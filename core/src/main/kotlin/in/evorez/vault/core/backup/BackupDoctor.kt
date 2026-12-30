package `in`.evorez.vault.core.backup

import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.format.VaultCodec
import `in`.evorez.vault.core.json.Json
import `in`.evorez.vault.core.json.str
import `in`.evorez.vault.core.model.ModelSerializer
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.now
import `in`.evorez.vault.core.util.Bytes

/**
 * Backup Doctor — a real recovery-verification pipeline.
 *
 * The single rule this class exists to enforce: *a file existing proves
 * nothing.*  A backup is only reported as recoverable after it has passed all
 * five stages in order, and each stage produces its own evidence.
 *
 *   1. EXISTS                  a non-empty file was supplied
 *   2. READABLE                the bytes decode and the container header parses
 *   3. INTEGRITY_VERIFIED      checksum / structural authentication holds
 *   4. DECRYPTION_VERIFIED     the passphrase (and key file, if required) opens it
 *   5. RESTORATION_VERIFIED    a restore into a *separate* vault was simulated
 *                              end-to-end and the restored content matches
 *
 * Nothing here mutates the live vault, and a failed verification never
 * overwrites a known-good backup.
 */
object BackupDoctor {

    enum class Stage(val number: Int, val label: String) {
        EXISTS(1, "Backup exists"),
        READABLE(2, "Backup readable"),
        INTEGRITY_VERIFIED(3, "Integrity verified"),
        DECRYPTION_VERIFIED(4, "Decryption verified"),
        RESTORATION_VERIFIED(5, "Restoration verified")
    }

    enum class Status { PASS, FAIL, NOT_REACHED, SKIPPED }

    data class StageResult(
        val stage: Stage,
        val status: Status,
        val detail: String
    )

    /** The specific problems the Doctor can diagnose. */
    enum class Finding {
        MISSING_BACKUP,
        OUTDATED_BACKUP,
        FAILED_BACKUP,
        INCOMPLETE_BACKUP,
        MISSING_RECOVERY_DEPENDENCY,
        INACCESSIBLE_DESTINATION,
        UNSUPPORTED_VERSION,
        CORRUPTED_BACKUP,
        INVALID_AUTHENTICATION,
        UNVERIFIED_RESTORE,
        MISSING_ASSOCIATED_FILES
    }

    data class Report(
        val stages: List<StageResult>,
        val findings: List<Finding>,
        val recoverable: Boolean,
        val highestStagePassed: Stage?,
        val vaultName: String?,
        val itemCount: Int?,
        val restoredItemCount: Int?,
        val sizeBytes: Long,
        val summary: String
    ) {
        fun stage(s: Stage): StageResult = stages.first { it.stage == s }
        val healthy: Boolean get() = recoverable && findings.isEmpty()
    }

    // ---------------------------------------------------------------- verify

    /**
     * Runs the five-stage verification.
     *
     * @param bytes           the backup file contents, or null when no file was found
     * @param passphrase      recovery passphrase; without it stage 4 cannot run
     * @param keyFileMaterial key-file material, when the backup used one
     * @param vaultModifiedAt when the live vault was last modified (for staleness)
     * @param lastGoodAt      timestamp of the last backup that passed all stages
     * @param maxAgeDays      age at which a backup is reported as outdated
     */
    fun verify(
        fileName: String,
        bytes: ByteArray?,
        passphrase: CharArray? = null,
        keyFileMaterial: ByteArray? = null,
        vaultModifiedAt: Long? = null,
        lastGoodAt: Long? = null,
        nowMillis: Long = now(),
        maxAgeDays: Int = 7
    ): Report {
        val results = ArrayList<StageResult>()
        val findings = LinkedHashSet<Finding>()
        var vaultName: String? = null
        var itemCount: Int? = null
        var restoredCount: Int? = null
        var opened: Vault? = null
        var headerKeyFile = false

        // ---------------------------------------------------------- stage 1
        if (bytes == null) {
            results += StageResult(Stage.EXISTS, Status.FAIL, "no backup file was found for $fileName")
            findings += Finding.MISSING_BACKUP
            return finish(results, findings, null, null, null, 0L)
        }
        if (bytes.isEmpty()) {
            results += StageResult(Stage.EXISTS, Status.FAIL, "the backup file is empty (0 bytes)")
            findings += Finding.INCOMPLETE_BACKUP
            return finish(results, findings, null, null, null, 0L)
        }
        results += StageResult(Stage.EXISTS, Status.PASS, "${bytes.size} bytes found")

        // ---------------------------------------------------------- stage 2
        val isEncrypted = isEvorezContainer(bytes)
        if (isEncrypted) {
            val info = VaultCodec.inspectStructure(bytes)
            headerKeyFile = info.keyFileUsed
            vaultName = info.vaultName
            if (info.reason == VaultCodec.CorruptReason.MAGIC || info.reason == VaultCodec.CorruptReason.TRUNCATED && info.formatVersion == null) {
                // Unparseable container: stage 2 fails, everything after is not reached.
                results += StageResult(Stage.READABLE, Status.FAIL, info.detail)
                if (info.reason == VaultCodec.CorruptReason.TRUNCATED) findings += Finding.INCOMPLETE_BACKUP
                else findings += Finding.CORRUPTED_BACKUP
                return finish(results, findings, vaultName, null, null, bytes.size.toLong())
            }
            results += StageResult(
                Stage.READABLE, Status.PASS,
                "Evorez container, format version ${info.formatVersion ?: "?"}, vault \"${info.vaultName ?: "?"}\"" +
                    if (info.keyFileUsed) ", key file required" else ""
            )
        } else {
            val text = runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()
            val looksJson = text != null && text.trimStart().startsWith("{")
            if (text == null || text.contains('\u0000')) {
                results += StageResult(Stage.READABLE, Status.FAIL, "file is not readable UTF-8 text and is not an Evorez container")
                findings += Finding.CORRUPTED_BACKUP
                return finish(results, findings, null, null, null, bytes.size.toLong())
            }
            if (!looksJson) {
                results += StageResult(Stage.READABLE, Status.FAIL, "unrecognised backup format")
                findings += Finding.UNSUPPORTED_VERSION
                return finish(results, findings, null, null, null, bytes.size.toLong())
            }
            results += StageResult(Stage.READABLE, Status.PASS, "plaintext JSON payload (not authenticated)")
        }

        // ---------------------------------------------------------- stage 3
        if (isEncrypted) {
            val info = VaultCodec.inspectStructure(bytes)
            if (!info.valid) {
                results += StageResult(Stage.INTEGRITY_VERIFIED, Status.FAIL, info.detail)
                findings += when (info.reason) {
                    VaultCodec.CorruptReason.VERSION -> Finding.UNSUPPORTED_VERSION
                    VaultCodec.CorruptReason.TRUNCATED -> Finding.INCOMPLETE_BACKUP
                    else -> Finding.CORRUPTED_BACKUP
                }
                return finish(results, findings, vaultName, null, null, bytes.size.toLong())
            }
            results += StageResult(Stage.INTEGRITY_VERIFIED, Status.PASS, "header checksum and structure valid")
        } else {
            // A plaintext payload has no signature over it; the best structural
            // check available is a full parse.
            val parsed = runCatching { ModelSerializer.vaultFromJson(String(bytes, Charsets.UTF_8)) }.getOrNull()
            if (parsed == null) {
                results += StageResult(Stage.INTEGRITY_VERIFIED, Status.FAIL, "JSON payload does not decode as an Evorez vault document")
                findings += Finding.CORRUPTED_BACKUP
                return finish(results, findings, null, null, null, bytes.size.toLong())
            }
            vaultName = parsed.name
            itemCount = parsed.items.size
            results += StageResult(Stage.INTEGRITY_VERIFIED, Status.PASS, "payload decodes structurally (no authentication on plaintext)")
        }

        // ---------------------------------------------------------- stage 4
        if (passphrase == null || passphrase.isEmpty()) {
            results += StageResult(Stage.DECRYPTION_VERIFIED, Status.SKIPPED, "no recovery passphrase supplied")
            findings += Finding.INVALID_AUTHENTICATION
            results += StageResult(Stage.RESTORATION_VERIFIED, Status.NOT_REACHED, "decryption has not been verified")
            findings += Finding.UNVERIFIED_RESTORE
            return finish(results, findings, vaultName, itemCount, null, bytes.size.toLong())
        }
        if (headerKeyFile && keyFileMaterial == null) {
            results += StageResult(Stage.DECRYPTION_VERIFIED, Status.FAIL, "this backup also requires its key file")
            findings += Finding.MISSING_RECOVERY_DEPENDENCY
            findings += Finding.MISSING_ASSOCIATED_FILES
            results += StageResult(Stage.RESTORATION_VERIFIED, Status.NOT_REACHED, "decryption has not been verified")
            findings += Finding.UNVERIFIED_RESTORE
            return finish(results, findings, vaultName, itemCount, null, bytes.size.toLong())
        }
        if (isEncrypted) {
            when (val r = VaultCodec.open(bytes, passphrase, keyFileMaterial)) {
                is VaultCodec.OpenResult.Success -> {
                    opened = r.vault
                    vaultName = r.vault.name
                    itemCount = r.vault.items.size
                    results += StageResult(Stage.DECRYPTION_VERIFIED, Status.PASS, "AES-256-GCM tag and payload hash verified")
                }
                is VaultCodec.OpenResult.WrongPassphrase -> {
                    results += StageResult(Stage.DECRYPTION_VERIFIED, Status.FAIL, "the recovery passphrase does not unlock this backup")
                    findings += Finding.INVALID_AUTHENTICATION
                    results += StageResult(Stage.RESTORATION_VERIFIED, Status.NOT_REACHED, "decryption has not been verified")
                    findings += Finding.UNVERIFIED_RESTORE
                    return finish(results, findings, vaultName, itemCount, null, bytes.size.toLong())
                }
                is VaultCodec.OpenResult.Corrupt -> {
                    results += StageResult(Stage.DECRYPTION_VERIFIED, Status.FAIL, "corrupt payload: ${r.detail}")
                    findings += Finding.CORRUPTED_BACKUP
                    results += StageResult(Stage.RESTORATION_VERIFIED, Status.NOT_REACHED, "decryption has not been verified")
                    findings += Finding.UNVERIFIED_RESTORE
                    return finish(results, findings, vaultName, itemCount, null, bytes.size.toLong())
                }
                is VaultCodec.OpenResult.Unsupported -> {
                    results += StageResult(Stage.DECRYPTION_VERIFIED, Status.FAIL, r.detail)
                    findings += Finding.UNSUPPORTED_VERSION
                    results += StageResult(Stage.RESTORATION_VERIFIED, Status.NOT_REACHED, "decryption has not been verified")
                    findings += Finding.UNVERIFIED_RESTORE
                    return finish(results, findings, vaultName, itemCount, null, bytes.size.toLong())
                }
            }
        } else {
            opened = runCatching { ModelSerializer.vaultFromJson(String(bytes, Charsets.UTF_8)) }.getOrNull()
            if (opened == null) {
                results += StageResult(Stage.DECRYPTION_VERIFIED, Status.FAIL, "payload could not be decoded")
                findings += Finding.CORRUPTED_BACKUP
                return finish(results, findings, vaultName, itemCount, null, bytes.size.toLong())
            }
            results += StageResult(Stage.DECRYPTION_VERIFIED, Status.PASS, "plaintext payload decoded (no encryption to verify)")
        }

        // ---------------------------------------------------------- stage 5
        val vault = opened
        if (vault == null) {
            results += StageResult(Stage.RESTORATION_VERIFIED, Status.FAIL, "nothing to restore")
            findings += Finding.UNVERIFIED_RESTORE
            return finish(results, findings, vaultName, itemCount, null, bytes.size.toLong())
        }
        val simulation = simulateRestore(vault, passphrase, keyFileMaterial)
        restoredCount = simulation.restoredItems
        if (simulation.ok) {
            results += StageResult(Stage.RESTORATION_VERIFIED, Status.PASS, simulation.detail)
        } else {
            results += StageResult(Stage.RESTORATION_VERIFIED, Status.FAIL, simulation.detail)
            findings += Finding.UNVERIFIED_RESTORE
        }

        // -------------------------------------------------- freshness findings
        if (vaultModifiedAt != null && lastGoodAt != null && vaultModifiedAt > lastGoodAt + 60_000L) {
            findings += Finding.OUTDATED_BACKUP
        }
        if (lastGoodAt != null && nowMillis - lastGoodAt > maxAgeDays * 24L * 3600L * 1000L) {
            findings += Finding.OUTDATED_BACKUP
        }
        if (vault.items.any { item -> item.title.isBlank() } && itemCount == 0) {
            findings += Finding.INCOMPLETE_BACKUP
        }
        return finish(results, findings, vaultName, itemCount, restoredCount, bytes.size.toLong())
    }

    private fun finish(
        partial: List<StageResult>,
        findings: Set<Finding>,
        vaultName: String?,
        itemCount: Int?,
        restoredCount: Int?,
        sizeBytes: Long
    ): Report {
        // Every report always lists all five stages so the UI can render a
        // stable checklist; stages not attempted are explicitly NOT_REACHED
        // rather than simply absent.
        val results = Stage.entries.map { stage ->
            partial.firstOrNull { it.stage == stage }
                ?: StageResult(stage, Status.NOT_REACHED, "not evaluated — an earlier stage failed")
        }
        val highest = results.filter { it.status == Status.PASS }.maxByOrNull { it.stage.number }?.stage
        val passedAll = Stage.entries.all { s -> results.any { it.stage == s && it.status == Status.PASS } }
        val summary = when {
            passedAll -> "Recoverable — all five verification stages passed" +
                (if (itemCount != null) " ($itemCount items restored in simulation)" else "")
            highest == null -> "Not recoverable — the backup could not be read"
            else -> "Not verified — stopped after stage ${highest.number} (${highest.label})"
        }
        return Report(
            stages = results,
            findings = findings.toList(),
            recoverable = passedAll,
            highestStagePassed = highest,
            vaultName = vaultName,
            itemCount = itemCount,
            restoredItemCount = restoredCount,
            sizeBytes = sizeBytes,
            summary = summary
        )
    }

    /** Cheap signature check that does not need the whole file to be valid. */
    fun isEvorezContainer(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        return bytes[0] == 'E'.code.toByte() && bytes[1] == 'V'.code.toByte() &&
            bytes[2] == 'R'.code.toByte() && bytes[3] == 'X'.code.toByte()
    }

    // ------------------------------------------------------- restore simulation

    data class RestoreSimulation(val ok: Boolean, val restoredItems: Int, val detail: String)

    /**
     * Restores [vault] into a brand-new vault, re-seals it under the same
     * passphrase, reopens the result and compares content.  This is the only
     * thing that earns stage 5.  It touches nothing outside memory.
     */
    fun simulateRestore(vault: Vault, passphrase: CharArray, keyFileMaterial: ByteArray?): RestoreSimulation {
        return try {
            val restored = `in`.evorez.vault.core.io.ImportExport.restoreAsNewVault(vault, vault.name + " (restore check)")
            val resealed = VaultCodec.seal(restored, passphrase, keyFileMaterial, SELF_TEST_ITERATIONS)
            when (val reopened = VaultCodec.open(resealed, passphrase, keyFileMaterial)) {
                is VaultCodec.OpenResult.Success -> {
                    val sameIds = reopened.vault.items.map { it.id } == restored.items.map { it.id }
                    val sameContent = ModelSerializer.vaultToJson(reopened.vault) == ModelSerializer.vaultToJson(restored)
                    if (sameIds && sameContent) {
                        RestoreSimulation(true, reopened.vault.items.size, "restored ${reopened.vault.items.size} items and reopened the rebuilt vault")
                    } else {
                        RestoreSimulation(false, reopened.vault.items.size, "restored vault differs from the original content")
                    }
                }
                else -> RestoreSimulation(false, 0, "rebuilt vault could not be reopened: $reopened")
            }
        } catch (t: Throwable) {
            RestoreSimulation(false, 0, "restore simulation failed: ${t.message}")
        }
    }

    /**
     * The simulation re-seals in memory, so it uses a lower iteration count to
     * stay fast on a phone.  It never writes this container anywhere; the
     * user-facing backup is always written with [Crypto.DEFAULT_ITERATIONS].
     */
    private const val SELF_TEST_ITERATIONS = Crypto.MIN_ITERATIONS

    // ------------------------------------------------------------ health view

    data class Health(
        val lastGoodAt: Long?,
        val ageDays: Int?,
        val state: State,
        val message: String,
        val findings: List<Finding>
    )

    enum class State { HEALTHY, STALE, NEVER_BACKED_UP, NEEDS_ATTENTION }

    /** Dashboard summary for the Security tab. */
    fun health(vault: Vault, lastGoodAt: Long?, nowMillis: Long = now(), maxAgeDays: Int = 7): Health {
        if (lastGoodAt == null) {
            return Health(null, null, State.NEVER_BACKED_UP, "No verified backup exists yet", listOf(Finding.MISSING_BACKUP))
        }
        val ageMs = (nowMillis - lastGoodAt).coerceAtLeast(0L)
        val ageDays = (ageMs / (24L * 3600L * 1000L)).toInt()
        val findings = ArrayList<Finding>()
        if (ageDays > maxAgeDays) findings += Finding.OUTDATED_BACKUP
        if (vault.modifiedAt > lastGoodAt + 60_000L) findings += Finding.OUTDATED_BACKUP
        return when {
            findings.isNotEmpty() -> Health(
                lastGoodAt, ageDays, State.STALE,
                "Last verified backup is $ageDays day(s) old and the vault has changed since", findings.distinct()
            )
            else -> Health(lastGoodAt, ageDays, State.HEALTHY, "Last verified backup is $ageDays day(s) old", emptyList())
        }
    }

    /** Recovery checklist shown by the Doctor. */
    fun checklist(): List<String> = listOf(
        "Store the backup file somewhere that survives losing this phone.",
        "If a key file is in use, store it separately from the backup.",
        "Memorise the recovery passphrase; it is never stored or recoverable.",
        "Run Backup Doctor after every import or bulk change.",
        "Restore into a separate vault at least once to prove the backup works."
    )
}
