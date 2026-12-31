package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.io.Kdbx
import `in`.evorez.vault.core.io.KdbxMapping
import `in`.evorez.vault.core.model.Folder
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault

/**
 * Phase 4 — KDBX interoperability tests.
 *
 * The mapping tests run in every build. The real-library round-trip only runs
 * where Kotpass is on the classpath (the Gradle/CI build), so the sandbox
 * suite still passes while CI proves the actual KDBX read/write path.
 */
object KdbxTests {

    fun register() {

        Check.test("Kdbx mapping: vault -> database -> vault round-trips logins and folders") {
            val original = Vault(
                name = "Work",
                folders = listOf(Folder(id = "f1", name = "Mail")),
                items = listOf(
                    LoginItem(
                        title = "Gmail",
                        username = "alice@example.com",
                        password = "s3cret",
                        urls = listOf("https://mail.google.com"),
                        notes = "recovery codes in note",
                        tags = listOf("mail", "work"),
                        totpSecret = "JBSWY3DPEHPK3PXP",
                        folderId = "f1"
                    ),
                    LoginItem(
                        title = "No group",
                        username = "bob",
                        password = "pw2",
                        urls = listOf("https://example.org")
                    )
                )
            )
            val db = KdbxMapping.databaseFrom(original)
            val restored = KdbxMapping.vaultFrom(db, "Work")

            val logins = restored.items.filterIsInstance<LoginItem>()
            Check.eq(2, logins.size, "both logins survive")
            val gmail = logins.first { it.title == "Gmail" }
            Check.eq("alice@example.com", gmail.username)
            Check.eq("s3cret", gmail.password)
            Check.eq("https://mail.google.com", gmail.urls.firstOrNull())
            Check.eq("JBSWY3DPEHPK3PXP", gmail.totpSecret)
            Check.eq("recovery codes in note", gmail.notes)
            Check.truth(gmail.tags.containsAll(listOf("mail", "work")), "tags survive")
            Check.truth(restored.folders.any { it.name == "Mail" }, "folder survives")
            val folder = restored.folders.first { it.name == "Mail" }
            Check.eq(folder.id, gmail.folderId, "login stays in its folder")
            Check.truth(restored.items.first { it.title == "No group" }.folderId == null, "ungrouped stays ungrouped")
        }

        Check.test("Kdbx mapping: notes become entries, unsupported items are not fabricated") {
            val v = Vault(name = "N", items = listOf(
                `in`.evorez.vault.core.model.NoteItem(title = "Wifi", notes = "password is hunter2")
            ))
            val db = KdbxMapping.databaseFrom(v)
            Check.eq(1, db.entries.size)
            Check.eq("Wifi", db.entries[0].title)
            Check.eq("password is hunter2", db.entries[0].notes)
        }

        Check.test("Kdbx engine reports availability and never throws on junk") {
            if (!Kdbx.available) {
                val r = Kdbx.read(byteArrayOf(1, 2, 3), "pass")
                Check.truth(r is Kdbx.ReadResult.Failure, "unavailable engine returns a failure, not a crash")
                Check.truth(Kdbx.write(Vault(name = "x"), "pass") == null, "no bytes when unavailable")
            } else {
                val r = Kdbx.read(byteArrayOf(1, 2, 3, 4, 5), "pass")
                Check.truth(r is Kdbx.ReadResult.Failure, "junk input is a clean failure")
            }
        }

        Check.test("Kdbx real round-trip: write then read preserves a login (Kotpass build only)") {
            if (!Kdbx.available) return@test
            val original = Vault(
                name = "Kotpass RT",
                folders = listOf(Folder(id = "f1", name = "Banking")),
                items = listOf(
                    LoginItem(
                        title = "Bank",
                        username = "alice",
                        password = "correct horse battery staple",
                        urls = listOf("https://bank.example"),
                        notes = "memo",
                        tags = listOf("finance"),
                        totpSecret = "JBSWY3DPEHPK3PXP",
                        folderId = "f1"
                    )
                )
            )
            val bytes = Kdbx.write(original, "master-passphrase")
            Check.truth(bytes != null && bytes.isNotEmpty(), "encode produced bytes")
            val read = Kdbx.read(bytes!!, "master-passphrase")
            Check.truth(read is Kdbx.ReadResult.Success, "written database reads back")
            read as Kdbx.ReadResult.Success
            Check.eq(1, read.summary.entryCount, "one entry in the summary")
            val login = read.vault.items.filterIsInstance<LoginItem>().firstOrNull { it.title == "Bank" }
            Check.truth(login != null, "login present after round-trip")
            Check.eq("alice", login!!.username)
            Check.eq("correct horse battery staple", login.password)
            Check.eq("https://bank.example", login.urls.firstOrNull())
            Check.eq("memo", login.notes)
            Check.truth(read.vault.folders.any { it.name == "Banking" }, "folder preserved")
            Check.eq("JBSWY3DPEHPK3PXP", login.totpSecret, "TOTP preserved")
        }

        Check.test("Kdbx real read rejects a wrong passphrase (Kotpass build only)") {
            if (!Kdbx.available) return@test
            val bytes = Kdbx.write(Vault(name = "V", items = listOf(LoginItem(title = "A", password = "b"))), "right")
            Check.truth(bytes != null)
            val wrong = Kdbx.read(bytes!!, "wrong")
            Check.truth(wrong is Kdbx.ReadResult.Failure, "wrong passphrase must fail, not return data")
        }
    }
}
