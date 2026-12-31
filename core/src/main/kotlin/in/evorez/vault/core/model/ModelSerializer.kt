package `in`.evorez.vault.core.model

import `in`.evorez.vault.core.json.Json
import `in`.evorez.vault.core.json.bool
import `in`.evorez.vault.core.json.int
import `in`.evorez.vault.core.json.list
import `in`.evorez.vault.core.json.obj
import `in`.evorez.vault.core.json.str
import `in`.evorez.vault.core.util.Bytes

/**
 * JSON (de)serialisation for the vault document.
 *
 * The on-disk payload is a single JSON object; the whole object is then sealed
 * inside the encrypted container (see VaultCodec).  Keeping the payload
 * JSON means the same mappers serve encrypted backup, `.evorez` export and the
 * import preview.
 */
object ModelSerializer {

    const val FORMAT = "evorez-vault"
    const val DOCUMENT_VERSION = 1

    // ------------------------------------------------------------------- write

    fun vaultToJson(vault: Vault): String {
        val doc = linkedMapOf(
            "format" to FORMAT,
            "documentVersion" to DOCUMENT_VERSION,
            "vault" to linkedMapOf(
                "id" to vault.id,
                "name" to vault.name,
                "createdAt" to vault.createdAt,
                "modifiedAt" to vault.modifiedAt
            ),
            "folders" to vault.folders.map { folderToJson(it) },
            "notebooks" to vault.notebooks.map { notebookToJson(it) },
            "authenticatorGroups" to vault.authenticatorGroups.map { groupToJson(it) },
            "items" to vault.items.map { itemToJson(it) }
        )
        return Json.write(doc)
    }

    private fun folderToJson(f: Folder) = linkedMapOf(
        "id" to f.id,
        "name" to f.name,
        "parentId" to f.parentId,
        "color" to f.color,
        "icon" to f.icon
    )

    private fun notebookToJson(n: Notebook) = linkedMapOf(
        "id" to n.id,
        "name" to n.name,
        "parentId" to n.parentId,
        "color" to n.color
    )

    private fun groupToJson(g: AuthenticatorGroup) = linkedMapOf(
        "id" to g.id,
        "name" to g.name,
        "colorIndex" to g.colorIndex,
        "createdAt" to g.createdAt
    )

    private fun groupFromJson(m: Map<String, Any?>) = AuthenticatorGroup(
        id = m.str("id") ?: newId(),
        name = m.str("name") ?: "",
        colorIndex = (m.int("colorIndex") ?: 0L).toInt(),
        createdAt = m.int("createdAt") ?: now()
    )

    private fun itemToJson(item: VaultItem): Map<String, Any?> {
        val base = linkedMapOf<String, Any?>(
            "id" to item.id,
            "type" to item.type.wire,
            "title" to item.title,
            "folderId" to item.folderId,
            "favorite" to item.favorite,
            "pinned" to item.pinned,
            "archived" to item.archived,
            "trashed" to item.trashed,
            "tags" to item.tags,
            "notes" to item.notes,
            "icon" to item.icon,
            "createdAt" to item.createdAt,
            "modifiedAt" to item.modifiedAt,
            "lastUsedAt" to item.lastUsedAt,
            "expiresAt" to item.expiresAt,
            "revision" to item.revision
        )
        when (item) {
            is LoginItem -> base.putAll(
                linkedMapOf(
                    "username" to item.username,
                    "email" to item.email,
                    "password" to item.password,
                    "urls" to item.urls,
                    "packageName" to item.packageName,
                    "appBindings" to item.appBindings.map { appBindingToJson(it) },
                    "passkeyId" to item.passkeyId,
                    "totpSecret" to item.totpSecret,
                    "recoveryCodes" to item.recoveryCodes,
                    "securityQuestions" to item.securityQuestions.map { fieldToJson(it) },
                    "customFields" to item.customFields.map { fieldToJson(it) },
                    "attachments" to item.attachments.map { attachmentToJson(it) },
                    "passwordHistory" to item.passwordHistory.map {
                        linkedMapOf("password" to it.password, "changedAt" to it.changedAt)
                    },
                    "relatedIds" to item.relatedIds
                )
            )
            is NoteItem -> base.putAll(
                linkedMapOf(
                    "kind" to item.kind.wire,
                    "content" to item.content,
                    "notebookId" to item.notebookId,
                    "color" to item.color,
                    "hidden" to item.hidden,
                    "attachments" to item.attachments.map { attachmentToJson(it) },
                    "versionHistory" to item.versionHistory.map {
                        linkedMapOf("content" to it.content, "savedAt" to it.savedAt)
                    },
                    "linkedNoteIds" to item.linkedNoteIds
                )
            )
            is TotpItem -> base.putAll(
                linkedMapOf(
                    "secret" to item.secret,
                    "issuer" to item.issuer,
                    "algorithm" to item.algorithm.wire,
                    "digits" to item.digits,
                    "period" to item.period,
                    "groupId" to item.groupId,
                    "linkedLoginId" to item.linkedLoginId,
                    "recoveryCodes" to item.recoveryCodes,
                    "kind" to item.kind,
                    "counter" to item.counter
                )
            )
            is DevProjectItem -> base.putAll(
                linkedMapOf(
                    "packageName" to item.packageName,
                    "repositoryUrl" to item.repositoryUrl,
                    "website" to item.website,
                    "developmentSecrets" to item.developmentSecrets.map { fieldToJson(it) },
                    "productionSecrets" to item.productionSecrets.map { fieldToJson(it) },
                    "linkedItemIds" to item.linkedItemIds,
                    "certificates" to item.certificates.map { certToJson(it) },
                    "signingProfiles" to item.signingProfiles.map { signingToJson(it) },
                    "recoveryInstructions" to item.recoveryInstructions,
                    "backupStatus" to item.backupStatus
                )
            )
            is FileItem -> base["attachment"] = item.attachment?.let { attachmentToJson(it) }
            is PasskeyItem -> base["passkey"] = item.passkey?.let {
                linkedMapOf(
                    "relyingParty" to it.relyingParty,
                    "credentialId" to it.credentialId,
                    "userHandle" to it.userHandle,
                    "provider" to it.provider,
                    "createdAt" to it.createdAt,
                    "privateKeyPkcs8" to it.privateKeyPkcs8,
                    "publicKeyCose" to it.publicKeyCose,
                    "userId" to it.userId,
                    "userName" to it.userName,
                    "userDisplayName" to it.userDisplayName,
                    "signCount" to it.signCount
                )
            }
        }
        return base
    }

    private fun fieldToJson(f: CustomField) = linkedMapOf(
        "name" to f.name,
        "value" to f.value,
        "protected" to f.protected
    )

    private fun attachmentToJson(a: Attachment) = linkedMapOf(
        "id" to a.id,
        "fileName" to a.fileName,
        "mimeType" to a.mimeType,
        "sizeBytes" to a.sizeBytes,
        "sha256" to a.sha256,
        "data" to Bytes.base64Encode(a.data)
    )

    private fun certToJson(c: CertificateMeta) = linkedMapOf(
        "owner" to c.owner,
        "issuer" to c.issuer,
        "sha1" to c.sha1,
        "sha256" to c.sha256,
        "validFrom" to c.validFrom,
        "validUntil" to c.validUntil,
        "keystoreFormat" to c.keystoreFormat
    )

    private fun signingToJson(s: SigningProfile) = linkedMapOf(
        "alias" to s.alias,
        "keystoreFormat" to s.keystoreFormat,
        "certificateOwner" to s.certificateOwner,
        "sha1" to s.sha1,
        "sha256" to s.sha256,
        "validFrom" to s.validFrom,
        "validUntil" to s.validUntil,
        "uploadKey" to s.uploadKey,
        "appSigningKey" to s.appSigningKey,
        "keystoreAttachmentId" to s.keystoreAttachmentId,
        "githubSecretNames" to s.githubSecretNames,
        "recoveryInstructions" to s.recoveryInstructions,
        "backupVerifiedAt" to s.backupVerifiedAt
    )

    // -------------------------------------------------------------------- read

    fun vaultFromJson(text: String): Vault {
        val doc = Json.parseObject(text)
        require(doc.str("format") == FORMAT) { "not an Evorez vault document" }
        val version = doc.int("documentVersion") ?: 1
        require(version <= DOCUMENT_VERSION) { "unsupported document version $version" }
        val v = doc.obj("vault") ?: throw IllegalArgumentException("missing vault object")
        val folders = (doc.list("folders") ?: emptyList()).map { folderFromJson(it as Map<String, Any?>) }
        val notebooks = (doc.list("notebooks") ?: emptyList()).map { notebookFromJson(it as Map<String, Any?>) }
        val groups = (doc.list("authenticatorGroups") ?: emptyList()).map { groupFromJson(it as Map<String, Any?>) }
        val items = (doc.list("items") ?: emptyList()).map { itemFromJson(it as Map<String, Any?>) }
        return Vault(
            id = v.str("id") ?: newId(),
            name = v.str("name") ?: "Vault",
            createdAt = v.int("createdAt") ?: now(),
            modifiedAt = v.int("modifiedAt") ?: now(),
            folders = folders,
            notebooks = notebooks,
            items = items,
            authenticatorGroups = groups
        )
    }

    private fun folderFromJson(m: Map<String, Any?>) = Folder(
        id = m.str("id") ?: newId(),
        name = m.str("name") ?: "",
        parentId = m.str("parentId"),
        color = m.str("color"),
        icon = m.str("icon")
    )

    private fun notebookFromJson(m: Map<String, Any?>) = Notebook(
        id = m.str("id") ?: newId(),
        name = m.str("name") ?: "",
        parentId = m.str("parentId"),
        color = m.str("color")
    )

    fun itemFromJson(m: Map<String, Any?>): VaultItem {
        val common = CommonFields(
            id = m.str("id") ?: newId(),
            type = ItemType.fromWire(m.str("type") ?: ""),
            title = m.str("title") ?: "",
            folderId = m.str("folderId"),
            favorite = m.bool("favorite") ?: false,
            pinned = m.bool("pinned") ?: false,
            archived = m.bool("archived") ?: false,
            trashed = m.bool("trashed") ?: false,
            tags = (m.list("tags") ?: emptyList()).mapNotNull { it as? String },
            notes = m.str("notes") ?: "",
            icon = m.str("icon"),
            createdAt = m.int("createdAt") ?: now(),
            modifiedAt = m.int("modifiedAt") ?: now(),
            lastUsedAt = m.int("lastUsedAt"),
            expiresAt = m.int("expiresAt"),
            revision = m.int("revision") ?: 1
        )
        return when (common.type) {
            ItemType.LOGIN -> LoginItem(
                id = common.id, title = common.title, folderId = common.folderId,
                favorite = common.favorite, pinned = common.pinned, archived = common.archived,
                trashed = common.trashed, tags = common.tags, notes = common.notes, icon = common.icon,
                createdAt = common.createdAt, modifiedAt = common.modifiedAt,
                lastUsedAt = common.lastUsedAt, expiresAt = common.expiresAt, revision = common.revision,
                username = m.str("username") ?: "",
                email = m.str("email") ?: "",
                password = m.str("password") ?: "",
                urls = stringList(m, "urls"),
                packageName = m.str("packageName"),
                appBindings = appBindingList(m, "appBindings"),
                passkeyId = m.str("passkeyId"),
                totpSecret = m.str("totpSecret"),
                recoveryCodes = stringList(m, "recoveryCodes"),
                securityQuestions = fieldList(m, "securityQuestions"),
                customFields = fieldList(m, "customFields"),
                attachments = attachmentList(m, "attachments"),
                passwordHistory = (m.list("passwordHistory") ?: emptyList()).map {
                    val o = it as Map<String, Any?>
                    PasswordRecord(o.str("password") ?: "", o.int("changedAt") ?: 0L)
                },
                relatedIds = stringList(m, "relatedIds")
            )
            ItemType.NOTE -> NoteItem(
                id = common.id, title = common.title, folderId = common.folderId,
                favorite = common.favorite, pinned = common.pinned, archived = common.archived,
                trashed = common.trashed, tags = common.tags, notes = common.notes, icon = common.icon,
                createdAt = common.createdAt, modifiedAt = common.modifiedAt,
                lastUsedAt = common.lastUsedAt, expiresAt = common.expiresAt, revision = common.revision,
                kind = NoteKind.fromWire(m.str("kind") ?: "plain"),
                content = m.str("content") ?: "",
                notebookId = m.str("notebookId"),
                color = m.str("color"),
                hidden = m.bool("hidden") ?: false,
                attachments = attachmentList(m, "attachments"),
                versionHistory = (m.list("versionHistory") ?: emptyList()).map {
                    val o = it as Map<String, Any?>
                    NoteVersion(o.str("content") ?: "", o.int("savedAt") ?: 0L)
                },
                linkedNoteIds = stringList(m, "linkedNoteIds")
            )
            ItemType.TOTP -> TotpItem(
                id = common.id, title = common.title, folderId = common.folderId,
                favorite = common.favorite, pinned = common.pinned, archived = common.archived,
                trashed = common.trashed, tags = common.tags, notes = common.notes, icon = common.icon,
                createdAt = common.createdAt, modifiedAt = common.modifiedAt,
                lastUsedAt = common.lastUsedAt, expiresAt = common.expiresAt, revision = common.revision,
                secret = m.str("secret") ?: "",
                issuer = m.str("issuer") ?: "",
                algorithm = TotpAlgorithm.fromWire(m.str("algorithm") ?: "SHA1"),
                digits = (m.int("digits") ?: 6L).toInt(),
                period = (m.int("period") ?: 30L).toInt(),
                groupId = m.str("groupId"),
                linkedLoginId = m.str("linkedLoginId"),
                recoveryCodes = stringList(m, "recoveryCodes"),
                kind = m.str("kind") ?: "totp",
                counter = m.int("counter") ?: 0L
            )
            ItemType.DEV_PROJECT -> DevProjectItem(
                id = common.id, title = common.title, folderId = common.folderId,
                favorite = common.favorite, pinned = common.pinned, archived = common.archived,
                trashed = common.trashed, tags = common.tags, notes = common.notes, icon = common.icon,
                createdAt = common.createdAt, modifiedAt = common.modifiedAt,
                lastUsedAt = common.lastUsedAt, expiresAt = common.expiresAt, revision = common.revision,
                packageName = m.str("packageName"),
                repositoryUrl = m.str("repositoryUrl"),
                website = m.str("website"),
                developmentSecrets = fieldList(m, "developmentSecrets"),
                productionSecrets = fieldList(m, "productionSecrets"),
                linkedItemIds = stringList(m, "linkedItemIds"),
                certificates = (m.list("certificates") ?: emptyList()).map { certFromJson(it as Map<String, Any?>) },
                signingProfiles = (m.list("signingProfiles") ?: emptyList()).map { signingFromJson(it as Map<String, Any?>) },
                recoveryInstructions = m.str("recoveryInstructions") ?: "",
                backupStatus = m.str("backupStatus") ?: "unknown"
            )
            ItemType.FILE -> FileItem(
                id = common.id, title = common.title, folderId = common.folderId,
                favorite = common.favorite, pinned = common.pinned, archived = common.archived,
                trashed = common.trashed, tags = common.tags, notes = common.notes, icon = common.icon,
                createdAt = common.createdAt, modifiedAt = common.modifiedAt,
                lastUsedAt = common.lastUsedAt, expiresAt = common.expiresAt, revision = common.revision,
                attachment = m.obj("attachment")?.let { attachmentFromJson(it) }
                    ?: attachmentList(m, "attachments").firstOrNull()
            )
            ItemType.PASSKEY -> PasskeyItem(
                id = common.id, title = common.title, folderId = common.folderId,
                favorite = common.favorite, pinned = common.pinned, archived = common.archived,
                trashed = common.trashed, tags = common.tags, notes = common.notes, icon = common.icon,
                createdAt = common.createdAt, modifiedAt = common.modifiedAt,
                lastUsedAt = common.lastUsedAt, expiresAt = common.expiresAt, revision = common.revision,
                passkey = m.obj("passkey")?.let {
                    PasskeyRef(
                        relyingParty = it.str("relyingParty") ?: "",
                        credentialId = it.str("credentialId") ?: "",
                        userHandle = it.str("userHandle"),
                        provider = it.str("provider") ?: "android",
                        createdAt = it.int("createdAt") ?: 0L,
                        privateKeyPkcs8 = it.str("privateKeyPkcs8"),
                        publicKeyCose = it.str("publicKeyCose"),
                        userId = it.str("userId"),
                        userName = it.str("userName"),
                        userDisplayName = it.str("userDisplayName"),
                        signCount = (it.int("signCount") ?: 0L).toInt()
                    )
                },
                linkedLoginId = m.str("linkedLoginId")
            )
            ItemType.IDENTITY -> LoginItem(
                id = common.id, title = common.title, folderId = common.folderId,
                favorite = common.favorite, pinned = common.pinned, archived = common.archived,
                trashed = common.trashed, tags = common.tags, notes = common.notes, icon = common.icon,
                createdAt = common.createdAt, modifiedAt = common.modifiedAt,
                lastUsedAt = common.lastUsedAt, expiresAt = common.expiresAt, revision = common.revision
            )
        }
    }

    private data class CommonFields(
        val id: String, val type: ItemType, val title: String, val folderId: String?,
        val favorite: Boolean, val pinned: Boolean, val archived: Boolean, val trashed: Boolean,
        val tags: List<String>, val notes: String, val icon: String?, val createdAt: Long,
        val modifiedAt: Long, val lastUsedAt: Long?, val expiresAt: Long?, val revision: Long
    )

    private fun stringList(m: Map<String, Any?>, key: String): List<String> =
        (m.list(key) ?: emptyList()).mapNotNull { it as? String }

    private fun appBindingToJson(b: AppBinding) = linkedMapOf(
        "packageName" to b.packageName,
        "certificateSha256" to b.certificateSha256,
        "displayName" to b.displayName,
        "verifiedAt" to b.verifiedAt
    )

    private fun appBindingList(m: Map<String, Any?>, key: String): List<AppBinding> =
        (m.list(key) ?: emptyList()).mapNotNull {
            val o = it as? Map<String, Any?> ?: return@mapNotNull null
            val pkg = o.str("packageName") ?: return@mapNotNull null
            val certs = (o.list("certificateSha256") ?: emptyList()).mapNotNull { c -> c as? String }
            AppBinding(
                packageName = pkg,
                certificateSha256 = certs,
                displayName = o.str("displayName"),
                verifiedAt = o.int("verifiedAt") ?: 0L
            )
        }

    private fun fieldList(m: Map<String, Any?>, key: String): List<CustomField> =
        (m.list(key) ?: emptyList()).map {
            val o = it as Map<String, Any?>
            CustomField(o.str("name") ?: "", o.str("value") ?: "", o.bool("protected") ?: false)
        }

    private fun attachmentList(m: Map<String, Any?>, key: String): List<Attachment> =
        (m.list(key) ?: emptyList()).map {
            val o = it as Map<String, Any?>
            Attachment(
                id = o.str("id") ?: newId(),
                fileName = o.str("fileName") ?: "",
                mimeType = o.str("mimeType") ?: "application/octet-stream",
                sizeBytes = o.int("sizeBytes") ?: 0L,
                sha256 = o.str("sha256") ?: "",
                data = (o.str("data") ?: "").let { b64 ->
                    try { Bytes.base64Decode(b64) } catch (t: Throwable) { ByteArray(0) }
                }
            )
        }

    private fun attachmentFromJson(o: Map<String, Any?>) = attachmentList(o, "x").let {
        Attachment(
            id = o.str("id") ?: newId(),
            fileName = o.str("fileName") ?: "",
            mimeType = o.str("mimeType") ?: "application/octet-stream",
            sizeBytes = o.int("sizeBytes") ?: 0L,
            sha256 = o.str("sha256") ?: "",
            data = (o.str("data") ?: "").let { b64 ->
                try { Bytes.base64Decode(b64) } catch (t: Throwable) { ByteArray(0) }
            }
        )
    }

    private fun certFromJson(o: Map<String, Any?>) = CertificateMeta(
        owner = o.str("owner") ?: "",
        issuer = o.str("issuer") ?: "",
        sha1 = o.str("sha1") ?: "",
        sha256 = o.str("sha256") ?: "",
        validFrom = o.int("validFrom") ?: 0L,
        validUntil = o.int("validUntil") ?: 0L,
        keystoreFormat = o.str("keystoreFormat")
    )

    private fun signingFromJson(o: Map<String, Any?>) = SigningProfile(
        alias = o.str("alias") ?: "",
        keystoreFormat = o.str("keystoreFormat") ?: "",
        certificateOwner = o.str("certificateOwner") ?: "",
        sha1 = o.str("sha1") ?: "",
        sha256 = o.str("sha256") ?: "",
        validFrom = o.int("validFrom") ?: 0L,
        validUntil = o.int("validUntil") ?: 0L,
        uploadKey = o.str("uploadKey"),
        appSigningKey = o.str("appSigningKey"),
        keystoreAttachmentId = o.str("keystoreAttachmentId"),
        githubSecretNames = stringList(o, "githubSecretNames"),
        recoveryInstructions = o.str("recoveryInstructions") ?: "",
        backupVerifiedAt = o.int("backupVerifiedAt")
    )
}
