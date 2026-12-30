package `in`.evorez.vault.core.ops

import `in`.evorez.vault.core.model.Folder
import `in`.evorez.vault.core.model.Notebook
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.VaultItem
import `in`.evorez.vault.core.model.newId
import `in`.evorez.vault.core.model.now

/**
 * Bulk and organisational operations over a vault.
 *
 * Every function is pure: it takes a [Vault] and returns a new one.  That makes
 * multi-select actions (move, tag, favourite, archive, delete) trivially
 * undoable and testable without a database.
 */
object VaultOps {

    // ---------------------------------------------------------------- folders

    /**
     * A folder node in a tree, built from the flat folder list.  Cycles in
     * stored data are broken defensively so a corrupt file cannot loop forever.
     */
    data class FolderNode(val folder: Folder, val children: List<FolderNode>, val depth: Int)

    fun folderTree(folders: List<Folder>): List<FolderNode> {
        val byParent = folders.groupBy { it.parentId }
        val visited = HashSet<String>()
        fun build(parentId: String?, depth: Int): List<FolderNode> {
            if (depth > 32) return emptyList()
            return byParent[parentId].orEmpty()
                .filter { visited.add(it.id) }
                .map { FolderNode(it, build(it.id, depth + 1), depth) }
        }
        val roots = build(null, 0)
        // Any folder whose parent does not exist is surfaced as a root so
        // nothing disappears from the UI.
        val known = folders.map { it.id }.toSet()
        val orphans = folders.filter { it.parentId != null && it.parentId !in known }
            .map { FolderNode(it, emptyList(), 0) }
        return roots + orphans
    }

    /** Flat list with depth, in display order. */
    fun flatten(tree: List<FolderNode>): List<FolderNode> = tree.flatMap { listOf(it) + flatten(it.children) }

    sealed class FolderResult {
        data class Ok(val vault: Vault, val folder: Folder) : FolderResult()
        data class Rejected(val reason: String) : FolderResult()
    }

    fun createFolder(vault: Vault, name: String, parentId: String? = null, color: String? = null): FolderResult {
        val clean = name.trim()
        if (clean.isEmpty()) return FolderResult.Rejected("Folder name cannot be empty")
        if (clean.length > 80) return FolderResult.Rejected("Folder name is too long")
        if (parentId != null && vault.folders.none { it.id == parentId }) {
            return FolderResult.Rejected("Parent folder does not exist")
        }
        if (vault.folders.any { it.name.equals(clean, ignoreCase = true) && it.parentId == parentId }) {
            return FolderResult.Rejected("A folder with that name already exists here")
        }
        val folder = Folder(newId(), clean, parentId, color)
        return FolderResult.Ok(vault.copy(folders = vault.folders + folder, modifiedAt = now()), folder)
    }

    fun renameFolder(vault: Vault, folderId: String, name: String): Vault {
        val clean = name.trim()
        if (clean.isEmpty()) return vault
        return vault.copy(
            folders = vault.folders.map { if (it.id == folderId) it.copy(name = clean) else it },
            modifiedAt = now()
        )
    }

    /** Moving a folder into its own descendant would orphan the whole subtree. */
    fun moveFolder(vault: Vault, folderId: String, newParentId: String?): Vault {
        if (newParentId != null && isDescendant(vault.folders, newParentId, folderId)) return vault
        if (newParentId == folderId) return vault
        return vault.copy(
            folders = vault.folders.map { if (it.id == folderId) it.copy(parentId = newParentId) else it },
            modifiedAt = now()
        )
    }

    fun isDescendant(folders: List<Folder>, candidateId: String, ancestorId: String): Boolean {
        var current = folders.firstOrNull { it.id == candidateId }
        var guard = 0
        while (current != null && guard++ < 64) {
            if (current.parentId == ancestorId) return true
            current = folders.firstOrNull { it.id == current?.parentId }
        }
        return false
    }

    fun deleteFolder(vault: Vault, folderId: String, deleteContents: Boolean): Vault {
        val childIds = vault.folders.filter { it.parentId == folderId }.map { it.id }
        val remainingFolders = vault.folders.filter { it.id != folderId }
            .map { if (it.parentId == folderId) it.copy(parentId = null) else it }
        val remainingItems = if (deleteContents) {
            vault.items.filter { it.folderId != folderId }
        } else {
            vault.items.map { if (it.folderId == folderId) withFolder(it, null) else it }
        }
        return vault.copy(
            folders = remainingFolders,
            items = remainingItems,
            modifiedAt = now()
        ).also { _ -> childIds.size }
    }

    // -------------------------------------------------------------- notebooks

    fun createNotebook(vault: Vault, name: String, parentId: String? = null, color: String? = null): FolderResult {
        val clean = name.trim()
        if (clean.isEmpty()) return FolderResult.Rejected("Notebook name cannot be empty")
        if (vault.notebooks.any { it.name.equals(clean, ignoreCase = true) && it.parentId == parentId }) {
            return FolderResult.Rejected("A notebook with that name already exists here")
        }
        val nb = Notebook(newId(), clean, parentId, color)
        return FolderResult.Ok(vault.copy(notebooks = vault.notebooks + nb, modifiedAt = now()), Folder(nb.id, nb.name, nb.parentId, nb.color))
    }

    data class NotebookNode(val notebook: Notebook, val children: List<NotebookNode>, val depth: Int)

    fun notebookTree(notebooks: List<Notebook>): List<NotebookNode> {
        val byParent = notebooks.groupBy { it.parentId }
        val visited = HashSet<String>()
        fun build(parentId: String?, depth: Int): List<NotebookNode> {
            if (depth > 32) return emptyList()
            return byParent[parentId].orEmpty()
                .filter { visited.add(it.id) }
                .map { NotebookNode(it, build(it.id, depth + 1), depth) }
        }
        val known = notebooks.map { it.id }.toSet()
        val roots = build(null, 0)
        val orphans = notebooks.filter { it.parentId != null && it.parentId !in known }
            .map { NotebookNode(it, emptyList(), 0) }
        return roots + orphans
    }

    fun moveNotebook(vault: Vault, notebookId: String, newParentId: String?): Vault {
        val folders = vault.notebooks.map { Folder(it.id, it.name, it.parentId, it.color) }
        if (newParentId != null && isDescendant(folders, newParentId, notebookId)) return vault
        if (newParentId == notebookId) return vault
        return vault.copy(
            notebooks = vault.notebooks.map { if (it.id == notebookId) it.copy(parentId = newParentId) else it },
            modifiedAt = now()
        )
    }

    // ------------------------------------------------------------------ bulk

    /** Applies a transformation to every selected item in one pass. */
    fun mapSelected(vault: Vault, ids: Set<String>, transform: (VaultItem) -> VaultItem): Vault {
        if (ids.isEmpty()) return vault
        return vault.copy(
            items = vault.items.map { if (it.id in ids) transform(it) else it },
            modifiedAt = now()
        )
    }

    fun moveToFolder(vault: Vault, ids: Set<String>, folderId: String?): Vault {
        if (folderId != null && vault.folders.none { it.id == folderId }) return vault
        return mapSelected(vault, ids) { withFolder(it, folderId) }
    }

    fun moveToNotebook(vault: Vault, ids: Set<String>, notebookId: String?): Vault {
        if (notebookId != null && vault.notebooks.none { it.id == notebookId }) return vault
        return vault.copy(
            items = vault.items.map { item ->
                if (item.id in ids && item is `in`.evorez.vault.core.model.NoteItem) item.copy(notebookId = notebookId) else item
            },
            modifiedAt = now()
        )
    }

    fun setFavorite(vault: Vault, ids: Set<String>, favorite: Boolean): Vault =
        mapSelected(vault, ids) { it.withFavorite(favorite) }

    fun setPinned(vault: Vault, ids: Set<String>, pinned: Boolean): Vault =
        mapSelected(vault, ids) { it.withPinned(pinned) }

    fun setArchived(vault: Vault, ids: Set<String>, archived: Boolean): Vault =
        mapSelected(vault, ids) { it.withArchived(archived) }

    fun setTrashed(vault: Vault, ids: Set<String>, trashed: Boolean): Vault =
        mapSelected(vault, ids) { it.withTrashed(trashed) }

    /** Adds tags to every selected item, without duplicating existing ones. */
    fun addTags(vault: Vault, ids: Set<String>, tags: List<String>): Vault {
        val clean = tags.map { it.trim() }.filter { it.isNotEmpty() && it.length <= 40 }.distinct()
        if (clean.isEmpty()) return vault
        return mapSelected(vault, ids) { item ->
            val merged = (item.tags + clean).distinctBy { it.lowercase() }
            item.withTags(merged)
        }
    }

    fun removeTags(vault: Vault, ids: Set<String>, tags: List<String>): Vault {
        val remove = tags.map { it.lowercase() }.toSet()
        return mapSelected(vault, ids) { item -> item.withTags(item.tags.filter { it.lowercase() !in remove }) }
    }

    /** Permanently removes selected items. */
    fun delete(vault: Vault, ids: Set<String>): Vault =
        vault.copy(items = vault.items.filter { it.id !in ids }, modifiedAt = now())

    /** Restores trashed items to the active list. */
    fun emptyTrash(vault: Vault): Vault =
        vault.copy(items = vault.items.filter { !it.trashed }, modifiedAt = now())

    /** Copies items under fresh ids (duplicate). */
    fun duplicate(vault: Vault, ids: Set<String>): Vault {
        val copies = vault.items.filter { it.id in ids }.map { reidOf(it) }
        if (copies.isEmpty()) return vault
        return vault.copy(items = vault.items + copies, modifiedAt = now())
    }

    /** All tags in the vault with counts, most used first. */
    fun tagCounts(vault: Vault): List<Pair<String, Int>> =
        vault.items.flatMap { it.tags }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
            .map { it.key to it.value }

    // ------------------------------------------------------------- item views

    private fun withFolder(item: VaultItem, folderId: String?): VaultItem = when (item) {
        is `in`.evorez.vault.core.model.LoginItem -> item.copy(folderId = folderId)
        is `in`.evorez.vault.core.model.NoteItem -> item.copy(folderId = folderId)
        is `in`.evorez.vault.core.model.TotpItem -> item.copy(folderId = folderId)
        is `in`.evorez.vault.core.model.DevProjectItem -> item.copy(folderId = folderId)
        is `in`.evorez.vault.core.model.FileItem -> item.copy(folderId = folderId)
        is `in`.evorez.vault.core.model.PasskeyItem -> item.copy(folderId = folderId)
    }

    private fun VaultItem.withFavorite(value: Boolean): VaultItem = when (this) {
        is `in`.evorez.vault.core.model.LoginItem -> copy(favorite = value)
        is `in`.evorez.vault.core.model.NoteItem -> copy(favorite = value)
        is `in`.evorez.vault.core.model.TotpItem -> copy(favorite = value)
        is `in`.evorez.vault.core.model.DevProjectItem -> copy(favorite = value)
        is `in`.evorez.vault.core.model.FileItem -> copy(favorite = value)
        is `in`.evorez.vault.core.model.PasskeyItem -> copy(favorite = value)
    }

    private fun VaultItem.withPinned(value: Boolean): VaultItem = when (this) {
        is `in`.evorez.vault.core.model.LoginItem -> copy(pinned = value)
        is `in`.evorez.vault.core.model.NoteItem -> copy(pinned = value)
        is `in`.evorez.vault.core.model.TotpItem -> copy(pinned = value)
        is `in`.evorez.vault.core.model.DevProjectItem -> copy(pinned = value)
        is `in`.evorez.vault.core.model.FileItem -> copy(pinned = value)
        is `in`.evorez.vault.core.model.PasskeyItem -> copy(pinned = value)
    }

    private fun VaultItem.withArchived(value: Boolean): VaultItem = when (this) {
        is `in`.evorez.vault.core.model.LoginItem -> copy(archived = value)
        is `in`.evorez.vault.core.model.NoteItem -> copy(archived = value)
        is `in`.evorez.vault.core.model.TotpItem -> copy(archived = value)
        is `in`.evorez.vault.core.model.DevProjectItem -> copy(archived = value)
        is `in`.evorez.vault.core.model.FileItem -> copy(archived = value)
        is `in`.evorez.vault.core.model.PasskeyItem -> copy(archived = value)
    }

    private fun VaultItem.withTrashed(value: Boolean): VaultItem = when (this) {
        is `in`.evorez.vault.core.model.LoginItem -> copy(trashed = value)
        is `in`.evorez.vault.core.model.NoteItem -> copy(trashed = value)
        is `in`.evorez.vault.core.model.TotpItem -> copy(trashed = value)
        is `in`.evorez.vault.core.model.DevProjectItem -> copy(trashed = value)
        is `in`.evorez.vault.core.model.FileItem -> copy(trashed = value)
        is `in`.evorez.vault.core.model.PasskeyItem -> copy(trashed = value)
    }

    private fun VaultItem.withTags(value: List<String>): VaultItem = when (this) {
        is `in`.evorez.vault.core.model.LoginItem -> copy(tags = value)
        is `in`.evorez.vault.core.model.NoteItem -> copy(tags = value)
        is `in`.evorez.vault.core.model.TotpItem -> copy(tags = value)
        is `in`.evorez.vault.core.model.DevProjectItem -> copy(tags = value)
        is `in`.evorez.vault.core.model.FileItem -> copy(tags = value)
        is `in`.evorez.vault.core.model.PasskeyItem -> copy(tags = value)
    }

    private fun reidOf(item: VaultItem): VaultItem = when (item) {
        is `in`.evorez.vault.core.model.LoginItem -> item.copy(id = newId(), title = item.title.ifEmpty { "Copy" }, modifiedAt = now())
        is `in`.evorez.vault.core.model.NoteItem -> item.copy(id = newId(), title = item.title.ifEmpty { "Copy" }, modifiedAt = now())
        is `in`.evorez.vault.core.model.TotpItem -> item.copy(id = newId(), modifiedAt = now())
        is `in`.evorez.vault.core.model.DevProjectItem -> item.copy(id = newId(), modifiedAt = now())
        is `in`.evorez.vault.core.model.FileItem -> item.copy(id = newId(), modifiedAt = now())
        is `in`.evorez.vault.core.model.PasskeyItem -> item.copy(id = newId(), modifiedAt = now())
    }
}
