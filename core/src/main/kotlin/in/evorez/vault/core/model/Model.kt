package `in`.evorez.vault.core.model

import `in`.evorez.vault.core.util.Rng

/**
 * Domain model for Vault Evo.
 *
 * One [Vault] holds every product surface (passwords, notes, developer
 * workspace, authenticator, files) as a flat list of [VaultItem]s.  Folders and
 * notebooks are separate trees so the same item can be referenced from either
 * organisational view without being duplicated.
 */

enum class ItemType(val wire: String) {
    LOGIN("login"),
    NOTE("note"),
    TOTP("totp"),
    DEV_PROJECT("dev_project"),
    FILE("file"),
    PASSKEY("passkey"),
    IDENTITY("identity");

    companion object {
        fun fromWire(value: String): ItemType =
            entries.firstOrNull { it.wire == value } ?: throw IllegalArgumentException("unknown item type: $value")
    }
}

enum class NoteKind(val wire: String) {
    PLAIN("plain"),
    RICH("rich"),
    MARKDOWN("markdown"),
    CHECKLIST("checklist"),
    CODE("code"),
    RECOVERY("recovery"),
    SECURE("secure"),
    IMAGE("image"),
    VOICE("voice");

    companion object {
        fun fromWire(value: String): NoteKind =
            entries.firstOrNull { it.wire == value } ?: PLAIN
    }
}

enum class TotpAlgorithm(val wire: String, val javaName: String) {
    SHA1("SHA1", "HmacSHA1"),
    SHA256("SHA256", "HmacSHA256"),
    SHA512("SHA512", "HmacSHA512");

    companion object {
        fun fromWire(value: String): TotpAlgorithm =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: SHA1
    }
}

/** A user-defined field. [protected] values are masked in the UI. */
data class CustomField(
    val name: String,
    val value: String,
    val protected: Boolean = false
)

/** An encrypted attachment. Bytes live inside the encrypted vault payload. */
data class Attachment(
    val id: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val data: ByteArray
) {
    override fun equals(other: Any?): Boolean = other is Attachment && other.id == id
    override fun hashCode(): Int = id.hashCode()
}

data class PasswordRecord(
    val password: String,
    val changedAt: Long
)

data class NoteVersion(
    val content: String,
    val savedAt: Long
)

data class Folder(
    val id: String,
    val name: String,
    val parentId: String? = null,
    val color: String? = null,
    val icon: String? = null
)

data class Notebook(
    val id: String,
    val name: String,
    val parentId: String? = null,
    val color: String? = null
)

/** An Android signing profile attached to a developer project. */
data class SigningProfile(
    val alias: String,
    val keystoreFormat: String,
    val certificateOwner: String,
    val sha1: String,
    val sha256: String,
    val validFrom: Long,
    val validUntil: Long,
    val uploadKey: String? = null,
    val appSigningKey: String? = null,
    val keystoreAttachmentId: String? = null,
    val githubSecretNames: List<String> = emptyList(),
    val recoveryInstructions: String = "",
    val backupVerifiedAt: Long? = null
)

/** Metadata extracted from a certificate/keystore — never the key material itself. */
data class CertificateMeta(
    val owner: String,
    val issuer: String,
    val sha1: String,
    val sha256: String,
    val validFrom: Long,
    val validUntil: Long,
    val keystoreFormat: String? = null
)

data class PasskeyRef(
    val relyingParty: String,
    val credentialId: String,
    val userHandle: String? = null,
    val provider: String = "android",
    val createdAt: Long = 0L,
    /** Base64 PKCS#8 private key; only present once created on this device. */
    val privateKeyPkcs8: String? = null,
    /** Base64 COSE_Key public key for the WebAuthn credential. */
    val publicKeyCose: String? = null,
    /** Base64 user id the passkey was registered for. */
    val userId: String? = null,
    val userName: String? = null,
    val userDisplayName: String? = null,
    /** Monotonic signature counter (WebAuthn signCount). */
    val signCount: Int = 0
)

/**
 * Trust pin between a saved login and a native Android application.
 *
 * `packageName` alone is NOT identity: any app can claim any package name
 * when sideloaded.  A binding therefore records the SHA-256 fingerprints of
 * the signing certificates observed when the user linked the app, and autofill
 * only serves the login while the caller's certificates still match.  A
 * rebuilt/updated app with the same signing key keeps working; a different key
 * (or a fake package) stops matching and the user is asked to re-confirm.
 */
data class AppBinding(
    val packageName: String,
    val certificateSha256: List<String>,
    val displayName: String? = null,
    val verifiedAt: Long = 0L
)

// ---------------------------------------------------------------------- items

sealed class VaultItem {
    abstract val id: String
    abstract val type: ItemType
    abstract val title: String
    abstract val folderId: String?
    abstract val favorite: Boolean
    abstract val pinned: Boolean
    abstract val archived: Boolean
    abstract val trashed: Boolean
    abstract val tags: List<String>
    abstract val notes: String
    abstract val icon: String?
    abstract val createdAt: Long
    abstract val modifiedAt: Long
    abstract val lastUsedAt: Long?
    abstract val expiresAt: Long?

    /** Monotonic revision counter used for conflict detection on import. */
    abstract val revision: Long

    open fun touches() {}
}

data class LoginItem(
    override val id: String = newId(),
    override val type: ItemType = ItemType.LOGIN,
    override val title: String = "",
    override val folderId: String? = null,
    override val favorite: Boolean = false,
    override val pinned: Boolean = false,
    override val archived: Boolean = false,
    override val trashed: Boolean = false,
    override val tags: List<String> = emptyList(),
    override val notes: String = "",
    override val icon: String? = null,
    override val createdAt: Long = now(),
    override val modifiedAt: Long = now(),
    override val lastUsedAt: Long? = null,
    override val expiresAt: Long? = null,
    override val revision: Long = 1,
    val username: String = "",
    val email: String = "",
    val password: String = "",
    val urls: List<String> = emptyList(),
    val packageName: String? = null,
    /** Certificate-pinned app links used by the AutofillService. */
    val appBindings: List<AppBinding> = emptyList(),
    val passkeyId: String? = null,
    val totpSecret: String? = null,
    val recoveryCodes: List<String> = emptyList(),
    val securityQuestions: List<CustomField> = emptyList(),
    val customFields: List<CustomField> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val passwordHistory: List<PasswordRecord> = emptyList(),
    val relatedIds: List<String> = emptyList()
) : VaultItem()

data class NoteItem(
    override val id: String = newId(),
    override val type: ItemType = ItemType.NOTE,
    override val title: String = "",
    override val folderId: String? = null,
    override val favorite: Boolean = false,
    override val pinned: Boolean = false,
    override val archived: Boolean = false,
    override val trashed: Boolean = false,
    override val tags: List<String> = emptyList(),
    override val notes: String = "",
    override val icon: String? = null,
    override val createdAt: Long = now(),
    override val modifiedAt: Long = now(),
    override val lastUsedAt: Long? = null,
    override val expiresAt: Long? = null,
    override val revision: Long = 1,
    val kind: NoteKind = NoteKind.PLAIN,
    val content: String = "",
    val notebookId: String? = null,
    val color: String? = null,
    val hidden: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
    val versionHistory: List<NoteVersion> = emptyList(),
    val linkedNoteIds: List<String> = emptyList()
) : VaultItem()

data class TotpItem(
    override val id: String = newId(),
    override val type: ItemType = ItemType.TOTP,
    override val title: String = "",
    override val folderId: String? = null,
    override val favorite: Boolean = false,
    override val pinned: Boolean = false,
    override val archived: Boolean = false,
    override val trashed: Boolean = false,
    override val tags: List<String> = emptyList(),
    override val notes: String = "",
    override val icon: String? = null,
    override val createdAt: Long = now(),
    override val modifiedAt: Long = now(),
    override val lastUsedAt: Long? = null,
    override val expiresAt: Long? = null,
    override val revision: Long = 1,
    val secret: String = "",
    val issuer: String = "",
    val algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
    val digits: Int = 6,
    val period: Int = 30,
    val groupId: String? = null,
    val linkedLoginId: String? = null,
    val recoveryCodes: List<String> = emptyList(),
    /** "totp" (default), "hotp" or "steam". */
    val kind: String = "totp",
    /** Moving factor for HOTP; ignored by TOTP. */
    val counter: Long = 0L
) : VaultItem() {
    val isHotp: Boolean get() = kind == "hotp"
    val isSteam: Boolean get() = kind == "steam"
}

/** A user-defined group used to organise authenticator entries. */
data class AuthenticatorGroup(
    val id: String = newId(),
    val name: String = "",
    val colorIndex: Int = 0,
    val createdAt: Long = now()
)

data class DevProjectItem(
    override val id: String = newId(),
    override val type: ItemType = ItemType.DEV_PROJECT,
    override val title: String = "",
    override val folderId: String? = null,
    override val favorite: Boolean = false,
    override val pinned: Boolean = false,
    override val archived: Boolean = false,
    override val trashed: Boolean = false,
    override val tags: List<String> = emptyList(),
    override val notes: String = "",
    override val icon: String? = null,
    override val createdAt: Long = now(),
    override val modifiedAt: Long = now(),
    override val lastUsedAt: Long? = null,
    override val expiresAt: Long? = null,
    override val revision: Long = 1,
    val packageName: String? = null,
    val repositoryUrl: String? = null,
    val website: String? = null,
    val developmentSecrets: List<CustomField> = emptyList(),
    val productionSecrets: List<CustomField> = emptyList(),
    val linkedItemIds: List<String> = emptyList(),
    val certificates: List<CertificateMeta> = emptyList(),
    val signingProfiles: List<SigningProfile> = emptyList(),
    val recoveryInstructions: String = "",
    val backupStatus: String = "unknown"
) : VaultItem()

data class FileItem(
    override val id: String = newId(),
    override val type: ItemType = ItemType.FILE,
    override val title: String = "",
    override val folderId: String? = null,
    override val favorite: Boolean = false,
    override val pinned: Boolean = false,
    override val archived: Boolean = false,
    override val trashed: Boolean = false,
    override val tags: List<String> = emptyList(),
    override val notes: String = "",
    override val icon: String? = null,
    override val createdAt: Long = now(),
    override val modifiedAt: Long = now(),
    override val lastUsedAt: Long? = null,
    override val expiresAt: Long? = null,
    override val revision: Long = 1,
    val attachment: Attachment? = null
) : VaultItem()

data class PasskeyItem(
    override val id: String = newId(),
    override val type: ItemType = ItemType.PASSKEY,
    override val title: String = "",
    override val folderId: String? = null,
    override val favorite: Boolean = false,
    override val pinned: Boolean = false,
    override val archived: Boolean = false,
    override val trashed: Boolean = false,
    override val tags: List<String> = emptyList(),
    override val notes: String = "",
    override val icon: String? = null,
    override val createdAt: Long = now(),
    override val modifiedAt: Long = now(),
    override val lastUsedAt: Long? = null,
    override val expiresAt: Long? = null,
    override val revision: Long = 1,
    val passkey: PasskeyRef? = null,
    val linkedLoginId: String? = null
) : VaultItem()

data class Vault(
    val id: String = newId(),
    val name: String,
    val createdAt: Long = now(),
    val modifiedAt: Long = now(),
    val folders: List<Folder> = emptyList(),
    val notebooks: List<Notebook> = emptyList(),
    val items: List<VaultItem> = emptyList(),
    val authenticatorGroups: List<AuthenticatorGroup> = emptyList()
) {
    fun authenticatorGroup(id: String?): AuthenticatorGroup? =
        authenticatorGroups.firstOrNull { it.id == id }

    /** TOTP entries grouped by their groupId (null key = ungrouped). */
    fun authenticatorSections(): List<Pair<AuthenticatorGroup?, List<TotpItem>>> {
        val live = totps().filter { !it.trashed }
        val out = ArrayList<Pair<AuthenticatorGroup?, List<TotpItem>>>()
        for (g in authenticatorGroups) {
            out += g to live.filter { it.groupId == g.id }
        }
        val known = authenticatorGroups.map { it.id }.toSet()
        val rest = live.filter { it.groupId == null || it.groupId !in known }
        if (rest.isNotEmpty()) out += null to rest
        return out
    }
    fun find(id: String): VaultItem? = items.firstOrNull { it.id == id }

    fun logins(): List<LoginItem> = items.filterIsInstance<LoginItem>()
    fun notes(): List<NoteItem> = items.filterIsInstance<NoteItem>()
    fun totps(): List<TotpItem> = items.filterIsInstance<TotpItem>()
    fun devProjects(): List<DevProjectItem> = items.filterIsInstance<DevProjectItem>()
    fun files(): List<FileItem> = items.filterIsInstance<FileItem>()

    /** Items that are neither archived nor in the trash. */
    fun active(): List<VaultItem> = items.filter { !it.archived && !it.trashed }
}

fun newId(): String {
    val bytes = `in`.evorez.vault.core.util.Bytes.random(16)
    val hex = `in`.evorez.vault.core.util.Bytes.toHex(bytes)
    return hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) +
        "-" + hex.substring(16, 20) + "-" + hex.substring(20, 32)
}

fun now(): Long = System.currentTimeMillis()
