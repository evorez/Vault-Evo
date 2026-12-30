package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.model.Folder
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.ops.VaultOps

object VaultOpsTests {

    private fun vault() = Vault(
        name = "V",
        folders = listOf(Folder("f1", "Work"), Folder("f2", "Clients", parentId = "f1")),
        items = listOf(
            LoginItem(id = "a", title = "A", password = "pa"),
            LoginItem(id = "b", title = "B", password = "pb"),
            NoteItem(id = "n", title = "Note", content = "x")
        )
    )

    fun register() {

        Check.test("folder tree nests children and reports depth") {
            val tree = VaultOps.folderTree(vault().folders)
            Check.eq(1, tree.size)
            Check.eq("Work", tree[0].folder.name)
            Check.eq(1, tree[0].children.size)
            Check.eq("Clients", tree[0].children[0].folder.name)
            Check.eq(1, tree[0].children[0].depth)
            Check.eq(2, VaultOps.flatten(tree).size)
        }

        Check.test("a folder with a missing parent is still shown at the root") {
            val folders = listOf(Folder("orphan", "Lost", parentId = "nope"))
            val tree = VaultOps.folderTree(folders)
            Check.eq(1, tree.size)
            Check.eq("orphan", tree[0].folder.id)
        }

        Check.test("cyclic folder data cannot loop forever") {
            val folders = listOf(Folder("x", "X", parentId = "y"), Folder("y", "Y", parentId = "x"))
            val tree = VaultOps.folderTree(folders)
            Check.truth(tree.size <= 2)
            Check.truth(VaultOps.flatten(tree).size <= 2)
        }

        Check.test("creating a folder validates name and parent") {
            val ok = VaultOps.createFolder(vault(), " Personal ")
            Check.truth(ok is VaultOps.FolderResult.Ok)
            val created = ok as VaultOps.FolderResult.Ok
            Check.eq("Personal", created.folder.name)
            Check.eq(3, created.vault.folders.size)
            Check.truth(VaultOps.createFolder(vault(), "   ") is VaultOps.FolderResult.Rejected)
            Check.truth(VaultOps.createFolder(vault(), "X", parentId = "missing") is VaultOps.FolderResult.Rejected)
            Check.truth(VaultOps.createFolder(vault(), "work") is VaultOps.FolderResult.Rejected)
        }

        Check.test("moving a folder into its own descendant is refused") {
            val moved = VaultOps.moveFolder(vault(), "f1", "f2")
            Check.eq(vault().folders, moved.folders, "cycle must be rejected")
            val valid = VaultOps.moveFolder(vault(), "f2", null)
            Check.truth(valid.folders.first { it.id == "f2" }.parentId == null)
        }

        Check.test("deleting a folder can keep or delete its contents") {
            val withItems = VaultOps.moveToFolder(vault(), setOf("a"), "f1")
            val kept = VaultOps.deleteFolder(withItems, "f1", deleteContents = false)
            Check.truth(kept.items.any { it.id == "a" }, "item should survive")
            Check.truth(kept.items.first { it.id == "a" }.folderId == null)
            Check.truth(kept.folders.none { it.id == "f1" })
            Check.truth(kept.folders.first { it.id == "f2" }.parentId == null, "child folder is reparented")

            val removed = VaultOps.deleteFolder(withItems, "f1", deleteContents = true)
            Check.truth(removed.items.none { it.id == "a" })
        }

        Check.test("notebooks form a tree and refuse cycles") {
            val v = (VaultOps.createNotebook(vault(), "Work") as VaultOps.FolderResult.Ok).vault
            val nb = v.notebooks.first()
            val child = (VaultOps.createNotebook(v, "Projects", parentId = nb.id) as VaultOps.FolderResult.Ok).vault
            val tree = VaultOps.notebookTree(child.notebooks)
            Check.eq(1, tree.size)
            Check.eq(1, tree[0].children.size)
            val cycled = VaultOps.moveNotebook(child, nb.id, child.notebooks.last().id)
            Check.eq(child.notebooks, cycled.notebooks)
            Check.truth(VaultOps.createNotebook(v, "work") is VaultOps.FolderResult.Rejected)
        }

        Check.test("bulk move, favourite, pin and archive apply to a selection only") {
            val moved = VaultOps.moveToFolder(vault(), setOf("a", "b"), "f1")
            Check.truth(moved.items.filter { it.id in setOf("a", "b") }.all { it.folderId == "f1" })
            Check.truth(moved.items.first { it.id == "n" }.folderId == null)

            val fav = VaultOps.setFavorite(vault(), setOf("a"), true)
            Check.truth(fav.items.first { it.id == "a" }.favorite)
            Check.truth(!fav.items.first { it.id == "b" }.favorite)

            val pinned = VaultOps.setPinned(vault(), setOf("n"), true)
            Check.truth(pinned.items.first { it.id == "n" }.pinned)

            val archived = VaultOps.setArchived(vault(), setOf("b"), true)
            Check.truth(archived.items.first { it.id == "b" }.archived)
            Check.eq(2, archived.active().size)
        }

        Check.test("bulk move rejects an unknown folder or notebook") {
            // Hold one instance: two freshly-built vaults can differ by a
            // millisecond in their `modifiedAt` timestamps.
            val base = vault()
            Check.eq(base.items, VaultOps.moveToFolder(base, setOf("a"), "missing").items)
            val nb = (VaultOps.createNotebook(base, "NB") as VaultOps.FolderResult.Ok).vault
            val moved = VaultOps.moveToNotebook(nb, setOf("n"), nb.notebooks.first().id)
            Check.eq(nb.notebooks.first().id, (moved.find("n") as NoteItem).notebookId)
            Check.eq(nb.items, VaultOps.moveToNotebook(nb, setOf("n"), "missing").items)
        }

        Check.test("bulk tag add and remove are deduplicated and case-insensitive") {
            val added = VaultOps.addTags(vault(), setOf("a", "b"), listOf("dev", "Dev", " work "))
            val a = added.find("a")!!
            Check.eq(listOf("dev", "work"), a.tags)
            Check.eq(listOf("dev", "work"), added.find("b")!!.tags)
            val again = VaultOps.addTags(added, setOf("a"), listOf("DEV"))
            Check.eq(2, again.find("a")!!.tags.size)
            val removed = VaultOps.removeTags(added, setOf("a"), listOf("DEV"))
            Check.eq(listOf("work"), removed.find("a")!!.tags)
        }

        Check.test("tag counts are ordered by frequency") {
            val tagged = VaultOps.addTags(vault(), setOf("a", "b", "n"), listOf("x"))
            val counts = VaultOps.tagCounts(tagged)
            Check.eq("x" to 3, counts.first())
        }

        Check.test("delete removes only selected items and emptyTrash clears trashed ones") {
            val trashed = VaultOps.setTrashed(vault(), setOf("b"), true)
            Check.eq(3, trashed.items.size)
            Check.eq(2, VaultOps.emptyTrash(trashed).items.size)
            val deleted = VaultOps.delete(vault(), setOf("a"))
            Check.eq(2, deleted.items.size)
            Check.truth(deleted.items.none { it.id == "a" })
        }

        Check.test("duplicate creates fresh ids and leaves originals untouched") {
            val dup = VaultOps.duplicate(vault(), setOf("a"))
            Check.eq(4, dup.items.size)
            Check.truth(dup.items.count { it.id == "a" } == 1, "original id must be unique")
            Check.truth(dup.items.map { it.id }.toSet().size == 4)
        }

        Check.test("bulk operations on an empty selection are a no-op") {
            // One instance: two separately built vaults can differ by a
            // millisecond in their timestamps.
            val base = vault()
            val moved = VaultOps.moveToFolder(base, emptySet(), "f1")
            Check.eq(base.items, moved.items)
            Check.eq(base.items, moved.items)
            Check.truth(moved === base, "an empty selection must return the same instance untouched")
            Check.eq(base.folders, VaultOps.setFavorite(base, emptySet(), true).folders)
            Check.truth(VaultOps.setArchived(base, emptySet(), true) === base, "archive no-op returns same instance")
            Check.truth(VaultOps.setPinned(base, emptySet(), true) === base, "pin no-op returns same instance")
        }
    }
}
