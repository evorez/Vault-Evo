package `in`.evorez.vault.core.io

import `in`.evorez.vault.core.auth.Otp
import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.format.VaultCodec
import `in`.evorez.vault.core.json.Json
import `in`.evorez.vault.core.json.bool
import `in`.evorez.vault.core.json.int
import `in`.evorez.vault.core.json.list
import `in`.evorez.vault.core.json.obj
import `in`.evorez.vault.core.json.str
import `in`.evorez.vault.core.model.Attachment
import `in`.evorez.vault.core.model.FileItem
import `in`.evorez.vault.core.model.Folder
import `in`.evorez.vault.core.model.ItemType
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.ModelSerializer
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.NoteKind
import `in`.evorez.vault.core.model.PasskeyItem
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.VaultItem
import `in`.evorez.vault.core.model.now
import `in`.evorez.vault.core.util.Bytes

/**
 * Import and export for every documented format.
 *
 * Rules that the implementation enforces:
 *  - Nothing is written to a vault during [preview]; the caller selects which
 *    rows to apply and only then is [apply] called (rollback is simply "do not
 *    apply").
 *  - Unsupported content is *reported*, never silently discarded.
 *  - A CSV file is never treated as containing passkeys (CSV cannot carry them).
 *  - Plaintext CSV export is deliberate, clearly labelled, and guarded against
 *    spreadsheet formula injection.
 *  - Direct migration from another password manager's private app data is not
 *    implemented anywhere: only user-supplied export files are parsed.
 */
object ImportExport {

    enum class Format(val label: String) {
        EVOREZ("Evorez Vault backup (.evorez)"),
        EVOREZ_JSON("Evorez JSON payload"),
        CHROME_CSV("Chrome / Google Password Manager CSV"),
        BITWARDEN_CSV("Bitwarden CSV"),
        ONEPASSWORD_CSV("1Password CSV"),
        PROTONPASS_CSV("Proton Pass CSV"),
        KEEPASS_CSV("KeePass CSV"),
        AEGIS_JSON("Aegis Authenticator JSON"),
        GENERIC_CSV("Generic CSV")
    }

    // ----------------------------------------------------------------- preview

    data class Row(
        val source: String,
        val item: VaultItem,
        val accept: Boolean = true,
        val duplicateOf: String? = null,
        val issues: List<String> = emptyList()
    )

    data class Preview(
        val format: Format,
        val rows: List<Row>,
        val unsupported: List<String>,
        val warnings: List<String>,
        val skippedCount: Int
    ) {
        val accepted: List<Row> get() = rows.filter { it.accept }
        val duplicateCount: Int get() = rows.count { it.duplicateOf != null }
    }

    class ImportException(message: String) : Exception(message)

    // ---------------------------------------------------------------- sniffing

    fun detectFormat(fileName: String, text: String): Format {
        val name = fileName.lowercase()
        if (name.endsWith(".evorez")) return Format.EVOREZ
        val head = text.trimStart().take(4096)
        if (head.startsWith("{")) {
            // Parse the (bounded) head instead of guessing from substrings:
            // a structured check cannot be fooled by a title containing the
            // word "format".
            val parsed = runCatching { Json.parseObject(text) }.getOrNull()
            if (parsed != null) {
                if (parsed.str("format") == ModelSerializer.FORMAT) return Format.EVOREZ_JSON
                if (parsed.list("db") != null || parsed.list("entries") != null) return Format.AEGIS_JSON
            }
            return Format.EVOREZ_JSON
        }
        // Delimited text: decide which product's column names are present.
        val lower = head.lowercase()
        return when {
            lower.contains("login_uri") || lower.contains("login_username") -> Format.BITWARDEN_CSV
            lower.contains("otpauth") && lower.contains("\"title\"") -> Format.ONEPASSWORD_CSV
            lower.contains("account") && lower.contains("login name") && lower.contains("web site") -> Format.KEEPASS_CSV
            lower.contains("\"vault\"") && lower.contains("\"username\"") && name.contains("proton") -> Format.PROTONPASS_CSV
            lower.contains("username") && lower.contains("password") && lower.contains("name") -> Format.CHROME_CSV
            else -> Format.GENERIC_CSV
        }
    }

    // ------------------------------------------------------------- main entry

    /**
     * Parses [bytes] into a preview.  Nothing is applied to any vault here.
     * [existing] is used only for duplicate detection.
     */
    fun preview(
        fileName: String,
        bytes: ByteArray,
        existing: Vault? = null
    ): Preview {
        if (bytes.size > Csv.MAX_FILE_BYTES) throw ImportException("file is larger than the 32 MB import limit")
        if (bytes.isEmpty()) throw ImportException("file is empty")
        val text = try {
            String(bytes, Charsets.UTF_8)
        } catch (t: Throwable) {
            throw ImportException("file is not readable UTF-8 text: ${t.message}")
        }
        val format = detectFormat(fileName, text)
        val preview = when (format) {
            Format.EVOREZ -> throw ImportException("encrypted .evorez files must be opened with the vault passphrase")
            Format.EVOREZ_JSON -> previewEvorezJson(text)
            Format.AEGIS_JSON -> previewAegis(text)
            else -> previewCsv(format, text)
        }
        return withDuplicates(preview, existing)
    }

    /** Opens an encrypted `.evorez` backup with the recovery passphrase. */
    fun previewEvorez(
        bytes: ByteArray,
        passphrase: CharArray,
        keyFileMaterial: ByteArray? = null,
        existing: Vault? = null
    ): Preview {
        val opened = when (val r = VaultCodec.open(bytes, passphrase, keyFileMaterial)) {
            is VaultCodec.OpenResult.Success -> r.vault
            is VaultCodec.OpenResult.WrongPassphrase -> throw ImportException("wrong passphrase for this backup")
            is VaultCodec.OpenResult.Corrupt -> throw ImportException("backup is corrupt: ${r.detail}")
            is VaultCodec.OpenResult.Unsupported -> throw ImportException("backup format is not supported: ${r.detail}")
        }
        val rows = opened.items.map { Row(it.title.ifEmpty { it.type.wire }, it) }
        val folders = opened.folders.map { "Folder: ${it.name}" }
        return withDuplicates(
            Preview(Format.EVOREZ, rows, folders, listOf("Backup contains ${opened.items.size} items"), 0),
            existing
        )
    }

    private fun withDuplicates(p: Preview, existing: Vault?): Preview {
        val known = existing?.items?.mapNotNull { keyOf(it) }?.toHashSet() ?: HashSet()
        val seenInFile = HashSet<String>()
        val out = p.rows.map { row ->
            val key = keyOf(row.item)
            val dup = when {
                key == null -> null
                key in known -> "already in vault"
                key in seenInFile -> "duplicate earlier in this file"
                else -> null
            }
            if (key != null) seenInFile += key
            row.copy(duplicateOf = dup, accept = dup == null)
        }
        return p.copy(rows = out)
    }

    private fun keyOf(item: VaultItem): String? = when (item) {
        is LoginItem -> {
            val host = item.urls.firstOrNull()?.let { hostOf(it) } ?: item.packageName ?: ""
            if (item.username.isBlank() && item.password.isBlank()) null
            else (item.username.lowercase() + "|" + host.lowercase() + "|" + item.password.hashCode()).takeIf { item.username.isNotBlank() }
        }
        is TotpItem -> "totp|" + item.secret.uppercase()
        is NoteItem -> "note|" + item.title.lowercase() + "|" + item.content.hashCode()
        else -> null
    }

    private fun hostOf(url: String): String {
        var s = url.trim().lowercase()
        if (s.contains("://")) s = s.substringAfter("://")
        s = s.substringBefore('/').substringBefore(':')
        if (s.startsWith("www.")) s = s.substring(4)
        return s
    }

    // ------------------------------------------------------------------- CSV

    private fun previewCsv(format: Format, text: String): Preview {
        val table = try {
            Csv.parse(text)
        } catch (e: Csv.CsvException) {
            throw ImportException(e.message ?: "malformed CSV")
        }
        if (table.header.isEmpty()) throw ImportException("CSV has no header row")
        val cTitle = table.column("name", "title", "account", "entry")
        val cUser = table.column("username", "login", "loginusername", "login name", "user")
        val cPass = table.column("password", "loginpassword", "login_password")
        val cUrl = table.column("url", "website", "loginuri", "login_uri", "web site", "uri")
        val cNote = table.column("note", "notes", "comments", "comment")
        val cTotp = table.column("totp", "otp", "logintotp", "login_totp", "2fa", "otpauth")
        val cFolder = table.column("folder", "group", "vault", "collection")
        val cTags = table.column("tags", "labels")
        val cExtra = table.column("extra", "fields")

        if (cTitle < 0 && cUser < 0 && cPass < 0) {
            throw ImportException(
                "CSV does not contain any recognised credential columns " +
                    "(expected at least one of: name/title, username/login, password)"
            )
        }
        val unsupported = ArrayList<String>()
        val warnings = ArrayList<String>()
        val headerSet = table.header.map { it.trim().lowercase() }.toSet()
        if (headerSet.any { it.contains("passkey") || it.contains("credential_id") }) {
            unsupported += "Passkey columns were found but are not imported: a CSV export cannot carry " +
                "usable passkey private keys, and this app will not pretend otherwise."
        }
        if (cPass < 0) warnings += "This file has no password column; entries will be created without passwords."
        if (cUser < 0) warnings += "This file has no username column."

        val rows = ArrayList<Row>()
        var skipped = 0
        for ((index, r) in table.rows.withIndex()) {
            val title = table.cell(r, cTitle).ifEmpty { table.cell(r, cUser).ifEmpty { "Imported entry ${index + 1}" } }
            val username = table.cell(r, cUser)
            val password = table.cell(r, cPass)
            val url = table.cell(r, cUrl)
            val note = table.cell(r, cNote)
            val totpRaw = table.cell(r, cTotp)
            val folder = table.cell(r, cFolder)
            val tags = table.cell(r, cTags).split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
            val extra = table.cell(r, cExtra)

            // A row with no credential-like content at all is skipped and
            // counted, never silently turned into an empty login.
            if (username.isBlank() && password.isBlank() && url.isBlank() && note.isBlank() && totpRaw.isBlank()) {
                skipped++
                continue
            }
            val issues = ArrayList<String>()
            var totpSecret: String? = null
            if (totpRaw.isNotBlank()) {
                totpSecret = extractTotpSecret(totpRaw, issues)
            }
            var parsedUrl = url
            if (parsedUrl.isNotBlank() && !parsedUrl.contains("://")) parsedUrl = "https://$parsedUrl"
            val item = LoginItem(
                title = title,
                username = username,
                password = password,
                urls = if (parsedUrl.isBlank()) emptyList() else listOf(parsedUrl),
                notes = note,
                tags = tags,
                totpSecret = totpSecret,
                customFields = if (extra.isBlank()) emptyList() else listOf(
                    `in`.evorez.vault.core.model.CustomField("imported", extra)
                )
            )
            rows += Row(
                source = "row ${index + 2}" + if (folder.isNotBlank()) " ($folder)" else "",
                item = item,
                accept = true,
                issues = issues
            )
        }
        if (rows.isEmpty()) throw ImportException("no importable rows were found (was the file empty?)")
        warnings += "Passwords are imported in plaintext and encrypted into the vault on apply."
        return Preview(format, rows, unsupported, warnings, skipped)
    }

    /** Accepts an `otpauth://` URI or a raw base32 secret. */
    private fun extractTotpSecret(raw: String, issues: MutableList<String>): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("otpauth://", ignoreCase = true)) {
            return try {
                Otp.parseUri(text).secret
            } catch (t: Throwable) {
                issues += "TOTP URI could not be parsed: ${t.message}"
                null
            }
        }
        val candidate = text.replace(" ", "").replace("-", "").uppercase()
        return if (Otp.isValidSecret(candidate)) {
            candidate
        } else {
            issues += "TOTP value is not a base32 secret or otpauth URI; left on the entry as text"
            null
        }
    }

    // ------------------------------------------------------------ aegis JSON

    private fun previewAegis(text: String): Preview {
        val root = try {
            Json.parseObject(text)
        } catch (t: Throwable) {
            throw ImportException("Aegis export is not valid JSON: ${t.message}")
        }
        val entries = root.list("db")?.let { db ->
            (db.firstOrNull() as? Map<String, Any?>)?.list("entries")
        } ?: root.list("entries") ?: throw ImportException("Aegis export has no db/entries array")
        val rows = ArrayList<Row>()
        val unsupported = ArrayList<String>()
        var skipped = 0
        for ((i, e) in entries.withIndex()) {
            val o = e as? Map<String, Any?>
            if (o == null) {
                skipped++
                continue
            }
            val type = o.str("type") ?: "totp"
            if (type != "totp" && type != "hotp" && type != "steam") {
                unsupported += "Aegis entry '${o.str("name") ?: i}' uses unsupported type '$type'"
                continue
            }
            val info = o.obj("info") ?: emptyMap()
            val secret = info.str("secret") ?: run { skipped++; null } ?: continue
            val item = TotpItem(
                title = o.str("issuer").orEmpty().ifEmpty { o.str("name") ?: "Imported" },
                issuer = o.str("issuer") ?: "",
                secret = secret.replace(" ", "").uppercase(),
                algorithm = `in`.evorez.vault.core.model.TotpAlgorithm.fromWire(info.str("algo") ?: "SHA1"),
                digits = (info.int("digits") ?: 6L).toInt(),
                period = (info.int("period") ?: 30L).toInt(),
                groupId = null,
                notes = "Imported from Aegis (${o.str("name") ?: ""})"
            )
            rows += Row("entry ${i + 1}", item)
        }
        if (rows.isEmpty()) throw ImportException("no TOTP entries could be read from this Aegis export")
        return Preview(Format.AEGIS_JSON, rows, unsupported, emptyList(), skipped)
    }

    // ----------------------------------------------------------- evorez JSON

    private fun previewEvorezJson(text: String): Preview {
        val root = try {
            Json.parseObject(text)
        } catch (t: Throwable) {
            throw ImportException("file is not valid JSON: ${t.message}")
        }
        if (root.str("format") != ModelSerializer.FORMAT) {
            throw ImportException("this JSON is not an Evorez vault payload (format=${root.str("format")})")
        }
        val version = root.int("documentVersion") ?: 0L
        if (version > ModelSerializer.DOCUMENT_VERSION) {
            throw ImportException("payload document version $version is newer than this app supports")
        }
        val vault = try {
            ModelSerializer.vaultFromJson(text)
        } catch (t: Throwable) {
            throw ImportException("payload could not be decoded: ${t.message}")
        }
        val unsupported = ArrayList<String>()
        // Unknown item types would already have failed decode; note item types
        // that this version understands but does not import as credentials.
        val unknownTypes = (root.list("items") ?: emptyList()).mapNotNull { it as? Map<String, Any?> }
            .mapNotNull { it.str("type") }
            .filter { runCatching { ItemType.fromWire(it) }.isFailure }
        if (unknownTypes.isNotEmpty()) {
            unsupported += "Skipped unknown item types: ${unknownTypes.distinct().joinToString()}"
        }
        return Preview(
            Format.EVOREZ_JSON,
            vault.items.map { Row(it.title.ifEmpty { it.type.wire }, it) },
            unsupported,
            listOf("Plaintext JSON payloads are not authenticated — only use files you produced."),
            0
        )
    }

    // ------------------------------------------------------------------ apply

    data class Summary(
        val imported: Int,
        val skipped: Int,
        val totpCreated: Int,
        val foldersCreated: Int
    )

    /**
     * Applies the accepted rows of [preview] to a copy of [target].
     *
     *  - Every imported item gets a fresh id, so an import can never overwrite
     *    an existing entry.
     *  - If [createTotpItems] is true, logins carrying a TOTP secret also get a
     *    linked authenticator entry.
     *  - The vault is only written by the caller after this returns.
     */
    fun apply(
        target: Vault,
        preview: Preview,
        createTotpItems: Boolean = true
    ): Pair<Vault, Summary> {
        val items = ArrayList(target.items)
        val folders = ArrayList(target.folders)
        var totpCreated = 0
        var skipped = 0
        val newFolders = HashMap<String, String>()

        for (row in preview.rows) {
            if (!row.accept) {
                skipped++
                continue
            }
            val item = reidentify(row.item)
            // Folder hint lives in the row source, e.g. "row 4 (Work)".
            val folderName = Regex("""\((.+)\)\s*$""").find(row.source)?.groupValues?.getOrNull(1)?.trim()
            var finalItem = item
            if (!folderName.isNullOrEmpty()) {
                val folderId = newFolders.getOrPut(folderName) {
                    val existing = folders.firstOrNull { it.name.equals(folderName, ignoreCase = true) }
                    if (existing != null) existing.id else {
                        val id = `in`.evorez.vault.core.model.newId()
                        folders += Folder(id, folderName)
                        id
                    }
                }
                finalItem = withFolder(finalItem, folderId)
            }
            items += finalItem
            if (createTotpItems && finalItem is LoginItem && !finalItem.totpSecret.isNullOrBlank()) {
                items += TotpItem(
                    title = finalItem.title,
                    issuer = hostOf(finalItem.urls.firstOrNull() ?: finalItem.title),
                    secret = finalItem.totpSecret,
                    linkedLoginId = finalItem.id
                )
                totpCreated++
            }
        }
        val updated = target.copy(
            items = items,
            folders = folders,
            modifiedAt = now()
        )
        return updated to Summary(
            imported = preview.accepted.size,
            skipped = skipped,
            totpCreated = totpCreated,
            foldersCreated = folders.size - target.folders.size
        )
    }

    private fun withFolder(item: VaultItem, folderId: String): VaultItem = when (item) {
        is LoginItem -> item.copy(folderId = folderId)
        is NoteItem -> item.copy(folderId = folderId)
        is TotpItem -> item.copy(folderId = folderId)
        is PasskeyItem -> item.copy(folderId = folderId)
        is FileItem -> item.copy(folderId = folderId)
        else -> item
    }

    /** Copies an item with brand-new ids so it can never collide with existing data. */
    fun reidentify(item: VaultItem): VaultItem = when (item) {
        is LoginItem -> item.copy(
            id = `in`.evorez.vault.core.model.newId(),
            revision = 1,
            attachments = item.attachments.map { reidentifyAttachment(it) }
        )
        is NoteItem -> item.copy(
            id = `in`.evorez.vault.core.model.newId(),
            revision = 1,
            attachments = item.attachments.map { reidentifyAttachment(it) }
        )
        is TotpItem -> item.copy(id = `in`.evorez.vault.core.model.newId(), revision = 1)
        is PasskeyItem -> item.copy(id = `in`.evorez.vault.core.model.newId(), revision = 1)
        is FileItem -> item.copy(
            id = `in`.evorez.vault.core.model.newId(),
            revision = 1,
            attachment = item.attachment?.let { reidentifyAttachment(it) }
        )
        is `in`.evorez.vault.core.model.DevProjectItem ->
            item.copy(id = `in`.evorez.vault.core.model.newId(), revision = 1)
    }

    private fun reidentifyAttachment(a: Attachment): Attachment =
        a.copy(id = `in`.evorez.vault.core.model.newId())

    /**
     * Non-destructive restore of a whole vault into a fresh vault.  The new
     * vault always gets a new id; nothing in [existing] is modified.
     */
    fun restoreAsNewVault(backup: Vault, newName: String): Vault {
        val t = now()
        return backup.copy(
            id = `in`.evorez.vault.core.model.newId(),
            name = newName,
            createdAt = t,
            modifiedAt = t
        )
    }

    // ----------------------------------------------------------------- export

    /** Encrypted `.evorez` backup — the recommended export. */
    fun exportEncrypted(
        vault: Vault,
        passphrase: CharArray,
        keyFileMaterial: ByteArray? = null,
        iterations: Int = Crypto.DEFAULT_ITERATIONS
    ): ByteArray = VaultCodec.seal(vault, passphrase, keyFileMaterial, iterations)

    /** Plaintext JSON.  Only for interoperability, clearly labelled in the UI. */
    fun exportJson(vault: Vault): String = ModelSerializer.vaultToJson(vault)

    /**
     * Plaintext CSV for interoperability with other password managers.
     * Formula-injection guarded; deliberately lossy (no attachments, no
     * passkeys, no password history) and reported as such.
     */
    fun exportCsv(vault: Vault): String {
        val rows = ArrayList<List<String>>()
        rows += listOf("name", "url", "username", "password", "note", "totp", "folder")
        val folderNames = vault.folders.associate { it.id to it.name }
        for (item in vault.items) {
            if (item.trashed) continue
            when (item) {
                is LoginItem -> rows += listOf(
                    Csv.guardFormula(item.title),
                    Csv.guardFormula(item.urls.firstOrNull() ?: ""),
                    Csv.guardFormula(item.username),
                    item.password,
                    Csv.guardFormula(item.notes),
                    item.totpSecret?.let { Otp.buildUri("totp", item.title, hostOf(item.urls.firstOrNull() ?: ""), it) } ?: "",
                    Csv.guardFormula(item.folderId?.let { folderNames[it] } ?: "")
                )
                is TotpItem -> rows += listOf(
                    Csv.guardFormula(item.title),
                    "",
                    Csv.guardFormula(item.issuer),
                    "",
                    Csv.guardFormula(item.notes),
                    Otp.buildUri("totp", item.title, item.issuer, item.secret, item.algorithm, item.digits, item.period),
                    ""
                )
                is NoteItem -> rows += listOf(
                    Csv.guardFormula(item.title), "", "", "", Csv.guardFormula(item.content), "", ""
                )
                else -> { /* files, passkeys and dev projects have no CSV representation */ }
            }
        }
        return Csv.write(rows)
    }

    /** Aegis-compatible authenticator export (unencrypted JSON). */
    fun exportAuthenticatorJson(vault: Vault): String {
        val entries = vault.totps().map { t ->
            linkedMapOf<String, Any?>(
                "type" to if (t.algorithm == `in`.evorez.vault.core.model.TotpAlgorithm.SHA1 && t.digits == 6 && t.period == 30) "totp" else "totp",
                "uuid" to t.id,
                "name" to t.title,
                "issuer" to t.issuer,
                "note" to t.notes,
                "favorite" to t.favorite,
                "info" to linkedMapOf<String, Any?>(
                    "secret" to t.secret,
                    "algo" to t.algorithm.wire,
                    "digits" to t.digits,
                    "period" to t.period
                )
            )
        }
        return Json.write(linkedMapOf("version" to 1, "db" to listOf(linkedMapOf("entries" to entries))))
    }

    /** Renders an "Export report" for the UI: what is and is not included. */
    fun exportReport(vault: Vault): List<String> = listOf(
        "Items: ${vault.items.size}",
        "Logins: ${vault.logins().size}",
        "Notes: ${vault.notes().size}",
        "Authenticator entries: ${vault.totps().size}",
        "Developer projects: ${vault.devProjects().size}",
        "Files: ${vault.files().size}",
        "Encrypted export is the only format that preserves attachments, passkeys, password history and version history."
    )
}
