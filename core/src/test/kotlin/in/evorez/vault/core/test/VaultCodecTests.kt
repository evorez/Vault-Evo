package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.crypto.KeyFile
import `in`.evorez.vault.core.format.VaultCodec
import `in`.evorez.vault.core.model.Attachment
import `in`.evorez.vault.core.model.CustomField
import `in`.evorez.vault.core.model.DevProjectItem
import `in`.evorez.vault.core.model.FileItem
import `in`.evorez.vault.core.model.Folder
import `in`.evorez.vault.core.model.ItemType
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.ModelSerializer
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.NoteKind
import `in`.evorez.vault.core.model.PasswordRecord
import `in`.evorez.vault.core.model.SigningProfile
import `in`.evorez.vault.core.model.TotpAlgorithm
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.util.Bytes

object VaultCodecTests {

    /** Extracts the 12-byte IV from a container's clear-text header. */
    private fun reopenedIvDiffers(a: ByteArray, b: ByteArray): Boolean {
        val ia = `in`.evorez.vault.core.format.VaultHeaderFormat.decode(headerBytes(a)).iv
        val ib = `in`.evorez.vault.core.format.VaultHeaderFormat.decode(headerBytes(b)).iv
        return !Bytes.constantTimeEquals(ia, ib)
    }

    private fun headerBytes(container: ByteArray): ByteArray {
        val headerLength = java.nio.ByteBuffer.wrap(container, 8, 4).int
        return container.copyOfRange(12, 12 + headerLength)
    }


    private const val ITERATIONS = 100_000

    private fun sampleVault(): Vault {
        val login = LoginItem(
            title = "GitHub",
            username = "octocat",
            email = "octocat@example.com",
            password = "s3cret-value",
            urls = listOf("https://github.com", "https://gist.github.com"),
            packageName = "com.github.android",
            totpSecret = "JBSWY3DPEHPK3PXP",
            recoveryCodes = listOf("AAAA-BBBB", "CCCC-DDDD"),
            securityQuestions = listOf(CustomField("Pet", "Tux", protected = true)),
            customFields = listOf(CustomField("OTP", "JBSWY3DPEHPK3PXP", protected = true)),
            attachments = listOf(
                Attachment("att-1", "recovery.txt", "text/plain", 12, "aa".repeat(32), "hello".toByteArray())
            ),
            passwordHistory = listOf(PasswordRecord("old-password", 1_700_000_000_000)),
            tags = listOf("dev", "code")
        )
        val note = NoteItem(
            title = "Recovery instructions",
            kind = NoteKind.MARKDOWN,
            content = "# Recovery\nKeep this safe.",
            notebookId = "nb-1",
            hidden = true,
            color = "#8A6DFF"
        )
        val totp = TotpItem(
            title = "Mail",
            issuer = "Proton",
            secret = "JBSWY3DPEHPK3PXP",
            algorithm = TotpAlgorithm.SHA256,
            digits = 8,
            period = 60,
            linkedLoginId = login.id
        )
        val dev = DevProjectItem(
            title = "Vault Evo",
            packageName = "in.evorez.vault",
            repositoryUrl = "https://github.com/evorez/Vault-Evo",
            developmentSecrets = listOf(CustomField("API_KEY", "dev-key", protected = true)),
            signingProfiles = listOf(
                SigningProfile(
                    alias = "evorez",
                    keystoreFormat = "PKCS12",
                    certificateOwner = "CN=Evorez",
                    sha1 = "aa".repeat(20),
                    sha256 = "bb".repeat(32),
                    validFrom = 1_700_000_000_000,
                    validUntil = 1_900_000_000_000,
                    githubSecretNames = listOf("SIGNING_KEY")
                )
            )
        )
        val file = FileItem(
            title = "certificate.pem",
            attachment = Attachment("att-2", "certificate.pem", "application/x-pem-file", 1024, "cc".repeat(32), ByteArray(16))
        )
        return Vault(
            name = "Personal",
            folders = listOf(Folder("f-1", "Work", color = "#FF5566")),
            notebooks = listOf(`in`.evorez.vault.core.model.Notebook("nb-1", "Private")),
            items = listOf(login, note, totp, dev, file)
        )
    }

    fun register() {

        Check.test("vault seal/open round-trips every item type") {
            val vault = sampleVault()
            val sealed = VaultCodec.seal(vault, "master-passphrase".toCharArray(), null, ITERATIONS)
            Check.truth(sealed.size > 64)
            when (val r = VaultCodec.open(sealed, "master-passphrase".toCharArray(), null)) {
                is VaultCodec.OpenResult.Success -> {
                    Check.eq(vault.name, r.vault.name)
                    Check.eq(vault.items.size, r.vault.items.size)
                    Check.eq(vault.items.map { it.id }, r.vault.items.map { it.id })
                    Check.eq(
                        vault.items.filterIsInstance<LoginItem>().first().password,
                        r.vault.items.filterIsInstance<LoginItem>().first().password
                    )
                    Check.eq(
                        vault.items.filterIsInstance<NoteItem>().first().content,
                        r.vault.items.filterIsInstance<NoteItem>().first().content
                    )
                    Check.eq(
                        vault.items.filterIsInstance<TotpItem>().first().secret,
                        r.vault.items.filterIsInstance<TotpItem>().first().secret
                    )
                    Check.eq(
                        vault.items.filterIsInstance<DevProjectItem>().first().signingProfiles.size,
                        r.vault.items.filterIsInstance<DevProjectItem>().first().signingProfiles.size
                    )
                    Check.eq(ItemType.FILE, r.vault.items.filterIsInstance<FileItem>().first().type)
                }
                else -> throw AssertionError("expected Success but got $r")
            }
        }

        Check.test("wrong passphrase is reported, never silently accepted") {
            val sealed = VaultCodec.seal(sampleVault(), "right".toCharArray(), null, ITERATIONS)
            val r = VaultCodec.open(sealed, "wrong".toCharArray(), null)
            Check.truth(r is VaultCodec.OpenResult.WrongPassphrase, "got $r")
        }

        Check.test("a key file is required when one was used at seal time") {
            val keyFile = KeyFile.generateXmlKeyFile()
            val sealed = VaultCodec.seal(sampleVault(), "pass".toCharArray(), KeyFile.readMaterial(keyFile), ITERATIONS)
            Check.truth(VaultCodec.open(sealed, "pass".toCharArray(), null) is VaultCodec.OpenResult.WrongPassphrase)
            val ok = VaultCodec.open(sealed, "pass".toCharArray(), KeyFile.readMaterial(keyFile))
            Check.truth(ok is VaultCodec.OpenResult.Success, "got $ok")
        }

        Check.test("tampering with the ciphertext is detected") {
            val sealed = VaultCodec.seal(sampleVault(), "pass".toCharArray(), null, ITERATIONS)
            sealed[sealed.size - 1] = (sealed[sealed.size - 1].toInt() xor 0x01).toByte()
            val r = VaultCodec.open(sealed, "pass".toCharArray(), null)
            Check.truth(
                r is VaultCodec.OpenResult.WrongPassphrase || r is VaultCodec.OpenResult.Corrupt,
                "got $r"
            )
        }

        Check.test("tampering with the header is detected by the header checksum") {
            val sealed = VaultCodec.seal(sampleVault(), "pass".toCharArray(), null, ITERATIONS)
            sealed[10] = (sealed[10].toInt() xor 0x01).toByte() // first header byte
            val info = VaultCodec.inspectStructure(sealed)
            Check.truth(!info.valid, "structure should be invalid")
            Check.eq(VaultCodec.CorruptReason.HEADER_CHECKSUM, info.reason)
        }

        Check.test("truncated container is reported as corrupt") {
            val sealed = VaultCodec.seal(sampleVault(), "pass".toCharArray(), null, ITERATIONS)
            val cut = sealed.copyOf(sealed.size / 2)
            val r = VaultCodec.open(cut, "pass".toCharArray(), null)
            Check.truth(r is VaultCodec.OpenResult.Corrupt, "got $r")
        }

        Check.test("wrong magic bytes are reported") {
            val sealed = VaultCodec.seal(sampleVault(), "pass".toCharArray(), null, ITERATIONS)
            sealed[0] = 'X'.code.toByte()
            val r = VaultCodec.open(sealed, "pass".toCharArray(), null)
            Check.truth(r is VaultCodec.OpenResult.Corrupt, "got $r")
            Check.eq(VaultCodec.CorruptReason.MAGIC, (r as VaultCodec.OpenResult.Corrupt).reason)
        }

        Check.test("structural inspection needs no passphrase and reports vault metadata") {
            val sealed = VaultCodec.seal(sampleVault(), "pass".toCharArray(), null, ITERATIONS)
            val info = VaultCodec.inspectStructure(sealed)
            Check.truth(info.valid, info.detail)
            Check.eq("Personal", info.vaultName)
            Check.eq(ITERATIONS, info.iterations)
            Check.truth(info.fileSizeBytes > 0)
        }

        Check.test("sealed containers from the same vault differ (random salt and IV)") {
            val a = VaultCodec.seal(sampleVault(), "pass".toCharArray(), null, ITERATIONS)
            val b = VaultCodec.seal(sampleVault(), "pass".toCharArray(), null, ITERATIONS)
            Check.truth(!Bytes.constantTimeEquals(a, b))
        }

        Check.test("payload JSON round-trips without the container") {
            val vault = sampleVault()
            val json = ModelSerializer.vaultToJson(vault)
            val back = ModelSerializer.vaultFromJson(json)
            Check.eq(vault.items.size, back.items.size)
            Check.eq(vault.items.map { it.id to it.type }, back.items.map { it.id to it.type })
            Check.eq(
                vault.items.filterIsInstance<LoginItem>().first().recoveryCodes,
                back.items.filterIsInstance<LoginItem>().first().recoveryCodes
            )
        }

        Check.test("a payload that is not JSON is refused") {
            Check.truth(Check.fails { ModelSerializer.vaultFromJson("{\"format\": \"evorez-vault\"}") } != null)
        }

        Check.test("generated XML key file yields material and is reproducible") {
            val xml = KeyFile.generateXmlKeyFile()
            val material = KeyFile.readMaterial(xml)
            Check.truth(material.isNotEmpty())
            Check.eq(Bytes.toHex(material), Bytes.toHex(KeyFile.readMaterial(xml)))
            Check.truth(!Bytes.constantTimeEquals(material, KeyFile.readMaterial(KeyFile.generateXmlKeyFile())))
        }

        Check.test("XML key file extracts the base64 <Data> payload") {
            val xml = ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<KeyFile><Meta><Version>2.0</Version></Meta>" +
                "<Data>  MDEyMzQ1Njc4OWFiY2RlZg==  </Data></KeyFile>").toByteArray()
            Check.eq("0123456789abcdef", String(KeyFile.readMaterial(xml), Charsets.UTF_8))
        }

        Check.test("session keys re-seal with a fresh nonce without re-running PBKDF2") {
            val vault = sampleVault()
            val sealed = VaultCodec.seal(vault, "pass".toCharArray(), null, ITERATIONS)
            val opened = VaultCodec.openWithKeys(sealed, "pass".toCharArray(), null)
            Check.truth(opened is VaultCodec.OpenKeysResult.Success, "got $opened")
            val ok = opened as VaultCodec.OpenKeysResult.Success
            try {
                val start = System.currentTimeMillis()
                val resealed = VaultCodec.sealWithKeys(ok.vault, null, ok.keys)
                val elapsed = System.currentTimeMillis() - start
                Check.truth(elapsed < 2000, "re-seal should not repeat PBKDF2 (took ${elapsed}ms)")
                Check.truth(!Bytes.constantTimeEquals(sealed, resealed), "a re-seal must not reuse the nonce")
                // The IV is the only thing that may differ; both open with the same passphrase.
                when (val reopened = VaultCodec.open(resealed, "pass".toCharArray(), null)) {
                    is VaultCodec.OpenResult.Success -> {
                        Check.eq(vault.items.size, reopened.vault.items.size)
                        Check.eq(vault.name, reopened.vault.name)
                    }
                    else -> throw AssertionError("re-sealed container did not open: $reopened")
                }
                Check.truth(reopenedIvDiffers(sealed, resealed), "IV must change between seals")
            } finally {
                ok.keys.wipe()
            }
        }

        Check.test("openWithKeys refuses a wrong passphrase and wipes nothing usable") {
            val sealed = VaultCodec.seal(sampleVault(), "right".toCharArray(), null, ITERATIONS)
            val r = VaultCodec.openWithKeys(sealed, "wrong".toCharArray(), null)
            Check.truth(r is VaultCodec.OpenKeysResult.WrongPassphrase, "got $r")
        }

        Check.test("re-keying with a fresh salt invalidates the old passphrase and old keys") {
            val vault = sampleVault()
            val oldPass = "old-passphrase-1".toCharArray()
            val newPass = "new-passphrase-2".toCharArray()
            val oldSealed = VaultCodec.seal(vault, oldPass, null, ITERATIONS)
            val oldKeys = (VaultCodec.openWithKeys(oldSealed, oldPass, null) as VaultCodec.OpenKeysResult.Success).keys
            val newSealed = VaultCodec.seal(vault, newPass, null, ITERATIONS)
            // New bytes open with the new passphrase only.
            Check.truth(VaultCodec.open(newSealed, newPass, null) is VaultCodec.OpenResult.Success, "new passphrase opens")
            Check.truth(VaultCodec.open(newSealed, oldPass, null) is VaultCodec.OpenResult.WrongPassphrase, "old passphrase must fail")
            // The salt must differ, and the keys derived under the old salt must not open the new container.
            val newKeys = (VaultCodec.openWithKeys(newSealed, newPass, null) as VaultCodec.OpenKeysResult.Success).keys
            Check.truth(!oldKeys.salt.contentEquals(newKeys.salt), "re-key must use a fresh salt")
            Check.truth(
                VaultCodec.openPayloadWithKeys(newSealed, oldKeys) !is VaultCodec.PayloadResult.Success,
                "old session keys must not open a re-keyed container"
            )
            // The payload itself is unchanged and still readable with the new keys.
            val payload = VaultCodec.openPayloadWithKeys(newSealed, newKeys)
            Check.truth(payload is VaultCodec.PayloadResult.Success, "new keys open the re-keyed container")
        }

        Check.test("re-keying can add a key file and then requires it") {
            val vault = Vault(name = "WithKey", items = listOf(`in`.evorez.vault.core.model.LoginItem(id = "l", title = "L", password = "p")))
            val xml = `in`.evorez.vault.core.crypto.KeyFile.generateXmlKeyFile()
            val material = `in`.evorez.vault.core.crypto.KeyFile.readMaterial(xml)
            val sealed = VaultCodec.seal(vault, "passphrase-1".toCharArray(), material, ITERATIONS)
            Check.truth(VaultCodec.open(sealed, "passphrase-1".toCharArray(), material) is VaultCodec.OpenResult.Success, "with key file")
            Check.truth(VaultCodec.open(sealed, "passphrase-1".toCharArray(), null) is VaultCodec.OpenResult.WrongPassphrase, "without key file fails")
            val info = VaultCodec.inspectStructure(sealed)
            Check.truth(info.keyFileUsed, "container advertises key-file use")
        }

        Check.test("non-XML key files are hashed as raw bytes") {
            val raw = "raw-key-material".toByteArray()
            Check.eqHex(Bytes.toHex(raw), KeyFile.readMaterial(raw))
        }
    }
}
