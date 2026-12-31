package `in`.evorez.vault.core.io

import app.keemobile.kotpass.constants.BasicField
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.modifiers.modifyContent
import app.keemobile.kotpass.database.modifiers.modifyGroup
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import app.keemobile.kotpass.models.Meta
import app.keemobile.kotpass.models.TimeData
import `in`.evorez.vault.core.model.Vault
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * KDBX engine backed by the maintained Kotpass library (Phase 4).
 *
 * Compiled only in the Gradle/CI build, where `app.keemobile:kotpass` resolves
 * from Maven Central. All KDBX cryptography (Argon2 / AES-KDF, AES / ChaCha20,
 * Salsa20) is Kotpass's; this file is pure mapping between Kotpass's database
 * model and the neutral [Kdbx] records.
 */
object KdbxEngine {

    val available: Boolean = true

    fun read(bytes: ByteArray, passphrase: String, keyFile: ByteArray?): Kdbx.ReadResult {
        return try {
            val db = KeePassDatabase.decode(ByteArrayInputStream(bytes), credentialsFor(passphrase, keyFile))
            val neutral = toNeutral(db)
            val name = db.content.meta.name.ifBlank { "Imported KDBX" }
            Kdbx.ReadResult.Success(
                summary = Kdbx.Summary(
                    format = "KDBX ${db.header.version.major}.${db.header.version.minor}",
                    entryCount = neutral.entries.size,
                    groupCount = neutral.groups.size
                ),
                vault = KdbxMapping.vaultFrom(neutral, name)
            )
        } catch (t: Throwable) {
            Kdbx.ReadResult.Failure(t.message ?: t.javaClass.simpleName)
        }
    }

    fun write(vault: Vault, passphrase: String, keyFile: ByteArray?): ByteArray? {
        return try {
            val neutral = KdbxMapping.databaseFrom(vault)
            var db: KeePassDatabase = KeePassDatabase.Ver4x.create(
                rootName = vault.name.ifBlank { "Evorez Vault" },
                meta = Meta(name = vault.name.ifBlank { "Evorez Vault" }, generator = "Evorez Vault"),
                credentials = credentialsFor(passphrase, keyFile)
            )
            val groupUuids = LinkedHashMap<String, UUID>()
            for (name in neutral.groups) {
                val newGroup = Group(uuid = UUID.randomUUID(), name = name)
                groupUuids[name] = newGroup.uuid
                db = db.modifyContent { copy(group = group.copy(groups = group.groups + newGroup)) }
            }
            for (e in neutral.entries) {
                val entry = entryFor(e)
                val target = e.group?.let { groupUuids[it] }
                db = if (target == null) {
                    db.modifyContent { copy(group = group.copy(entries = group.entries + entry)) }
                } else {
                    db.modifyGroup(target) { copy(entries = entries + entry) }
                }
            }
            val out = ByteArrayOutputStream()
            db.encode(out)
            out.toByteArray()
        } catch (t: Throwable) {
            null
        }
    }

    private fun credentialsFor(passphrase: String, keyFile: ByteArray?): Credentials {
        val pass = EncryptedValue.fromString(passphrase)
        return if (keyFile == null) Credentials.from(pass) else Credentials.from(pass, keyFile)
    }

    private fun toNeutral(db: KeePassDatabase): Kdbx.Database {
        val entries = ArrayList<Kdbx.Entry>()
        val groups = LinkedHashSet<String>()
        val recycleUuid = db.content.meta.recycleBinUuid

        fun walk(group: Group, isRoot: Boolean) {
            if (group.uuid == recycleUuid) return // never import the recycle bin
            if (!isRoot && group.name.isNotBlank()) groups.add(group.name)
            for (e in group.entries) entries.add(neutralEntry(e, if (isRoot) null else group.name))
            for (child in group.groups) walk(child, false)
        }
        walk(db.content.group, true)

        val recycleName = recycleUuid?.let { uuid ->
            db.content.group.findChildGroup(recycleBinUuid = null, predicate = { it.uuid == uuid })?.second?.name
        }
        return Kdbx.Database(entries = entries, groups = groups.toList(), recycleBin = recycleName)
    }

    private fun neutralEntry(e: Entry, group: String?): Kdbx.Entry {
        val fields = e.fields
        val totp = fields["otp"]?.content ?: fields["TOTP"]?.content ?: fields["TimeOtp-Secret-Base32"]?.content
        return Kdbx.Entry(
            title = e[BasicField.Title]?.content.orEmpty(),
            username = e[BasicField.UserName]?.content.orEmpty(),
            password = e[BasicField.Password]?.content.orEmpty(),
            url = e[BasicField.Url]?.content.orEmpty(),
            notes = e[BasicField.Notes]?.content.orEmpty(),
            group = group,
            totp = totp,
            tags = e.tags
        )
    }

    private fun entryFor(e: Kdbx.Entry): Entry {
        var fields = EntryFields.createDefault()
            .plus(BasicField.Title() to EntryValue.Plain(e.title))
            .plus(BasicField.UserName() to EntryValue.Plain(e.username))
            .plus(BasicField.Password() to EntryValue.Encrypted(EncryptedValue.fromString(e.password)))
            .plus(BasicField.Url() to EntryValue.Plain(e.url))
            .plus(BasicField.Notes() to EntryValue.Plain(e.notes))
        if (e.totp != null) {
            fields = fields.plus("otp" to EntryValue.Encrypted(EncryptedValue.fromString(e.totp)))
        }
        return Entry(uuid = UUID.randomUUID(), times = TimeData.create(), fields = fields, tags = e.tags)
    }
}
