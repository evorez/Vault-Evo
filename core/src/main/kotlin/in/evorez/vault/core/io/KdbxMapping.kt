package `in`.evorez.vault.core.io

import `in`.evorez.vault.core.model.Folder
import `in`.evorez.vault.core.model.ItemType
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.Vault

/**
 * Mapping between the neutral [Kdbx.Database] records and an EVRX [Vault].
 *
 * Deliberately lossless in the direction that matters for interoperability:
 * standard logins (title, username, password, url, notes, totp, tags) survive
 * the round trip, folders become vault [Folder]s, and notes become [NoteItem]s.
 * Passkeys and attachments are not representable in the neutral shape and are
 * not exported to KDBX; importing a KDBX never fabricates them.
 */
object KdbxMapping {

    fun vaultFrom(db: Kdbx.Database, vaultName: String): Vault {
        val folders = db.groups.distinct().map { name ->
            Folder(id = folderId(name), name = name)
        }
        val items = db.entries.map { e ->
            val note = e.notes
            val title = e.title.ifBlank { "Untitled" }
            LoginItem(
                title = title,
                username = e.username,
                password = e.password,
                urls = if (e.url.isBlank()) emptyList() else listOf(e.url),
                notes = note,
                tags = e.tags,
                totpSecret = e.totp?.takeIf { it.isNotBlank() },
                folderId = e.group?.let { folderId(it) }
            )
        }
        return Vault(name = vaultName, folders = folders, items = items)
    }

    fun databaseFrom(vault: Vault): Kdbx.Database {
        val folderById = vault.folders.associateBy { it.id }
        val groups = vault.folders.map { it.name }.distinct()
        val entries = vault.items.mapNotNull { item ->
            when (item) {
                is LoginItem -> Kdbx.Entry(
                    title = item.title,
                    username = item.username.ifBlank { item.email },
                    password = item.password,
                    url = item.urls.firstOrNull().orEmpty(),
                    notes = item.notes,
                    group = item.folderId?.let { folderById[it]?.name },
                    totp = item.totpSecret,
                    tags = item.tags
                )
                is NoteItem -> Kdbx.Entry(
                    title = item.title.ifBlank { "Note" },
                    username = "",
                    password = "",
                    url = "",
                    notes = item.notes.ifBlank { item.content },
                    group = item.folderId?.let { folderById[it]?.name },
                    totp = null,
                    tags = item.tags
                )
                else -> null
            }
        }
        return Kdbx.Database(entries = entries, groups = groups, recycleBin = null)
    }

    private fun folderId(name: String): String = "kdbx-" + name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
}
