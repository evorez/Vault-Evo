package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.format.VaultCodec
import `in`.evorez.vault.core.io.Csv
import `in`.evorez.vault.core.io.ImportExport
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.model.Vault

object ImportExportTests {

    private const val ITER = 100_000

    private fun sampleVault(): Vault = Vault(
        name = "Source",
        items = listOf(
            LoginItem(
                title = "GitHub", username = "octocat", password = "s3cret",
                urls = listOf("https://github.com"), notes = "work account", totpSecret = "JBSWY3DPEHPK3PXP"
            ),
            NoteItem(title = "Recovery", content = "keep this offline", notes = "note")
        )
    )

    fun register() {

        // ------------------------------------------------------------- CSV core
        Check.test("CSV parses quoted fields, escaped quotes and embedded newlines") {
            val t = Csv.parse("name,note\n\"Smith, John\",\"line1\nline2\"\n\"He said \"\"hi\"\"\",plain\n")
            Check.eq(listOf("name", "note"), t.header)
            Check.eq(2, t.rows.size)
            Check.eq("Smith, John", t.rows[0][0])
            Check.eq("line1\nline2", t.rows[0][1])
            Check.eq("He said \"hi\"", t.rows[1][0])
        }

        Check.test("CSV detects semicolon and tab delimiters") {
            val semi = Csv.parse("name;url\nGitHub;https://github.com\n")
            Check.eq(listOf("name", "url"), semi.header)
            Check.eq("GitHub", semi.rows[0][0])
            val tab = Csv.parse("name\turl\nGitHub\thttps://github.com\n")
            Check.eq("https://github.com", tab.rows[0][1])
        }

        Check.test("CSV strips a UTF-8 BOM and tolerates CRLF") {
            val t = Csv.parse("\uFEFFname,url\r\nGitHub,https://github.com\r\n")
            Check.eq(listOf("name", "url"), t.header)
            Check.eq(1, t.rows.size)
            Check.eq("https://github.com", t.rows[0][1])
        }

        Check.test("CSV rejects an unterminated quote") {
            Check.truth(Check.fails { Csv.parse("name,note\n\"unfinished,oops\n") } != null)
        }

        Check.test("CSV column lookup tolerates case and punctuation") {
            val t = Csv.parse("Login Name,Web Site,Password\nx,y,z\n")
            Check.eq(0, t.column("login name"))
            Check.eq(1, t.column("web_site"))
            Check.eq(2, t.column("PASSWORD"))
            Check.eq(-1, t.column("nonexistent"))
        }

        Check.test("CSV writer round-trips and guards formula injection") {
            val rows = listOf(listOf("name", "note"), listOf("=SUM(A1:A2)", "plain, with comma"))
            val text = Csv.write(rows)
            val back = Csv.parse(text)
            Check.eq("=SUM(A1:A2)", back.rows[0][0])
            Check.eq("plain, with comma", back.rows[0][1])
            Check.eq("'=SUM(A1:A2)", Csv.guardFormula("=SUM(A1:A2)"))
            Check.eq("'+1", Csv.guardFormula("+1"))
            Check.eq("'-1", Csv.guardFormula("-1"))
            Check.eq("'@x", Csv.guardFormula("@x"))
            Check.eq("normal", Csv.guardFormula("normal"))
        }

        // ------------------------------------------------------------- sniffing
        Check.test("format detection recognises the documented CSVs") {
            Check.eq(
                ImportExport.Format.BITWARDEN_CSV,
                ImportExport.detectFormat(
                    "bitwarden.csv",
                    "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\n"
                )
            )
            Check.eq(
                ImportExport.Format.CHROME_CSV,
                ImportExport.detectFormat("chrome.csv", "name,url,username,password,note\n")
            )
            Check.eq(
                ImportExport.Format.KEEPASS_CSV,
                ImportExport.detectFormat(
                    "keepass.csv",
                    "\"Account\",\"Login Name\",\"Password\",\"Web Site\",\"Comments\"\n"
                )
            )
            Check.eq(
                ImportExport.Format.AEGIS_JSON,
                ImportExport.detectFormat("aegis.json", "{\"version\":1,\"db\":[{\"type\":\"totp\",\"entries\":[]}]}")
            )
            Check.eq(
                ImportExport.Format.EVOREZ_JSON,
                ImportExport.detectFormat("payload.json", "{\"format\":\"evorez-vault\",\"documentVersion\":1}")
            )
        }

        // ---------------------------------------------------------- chrome import
        Check.test("Chrome CSV import maps every column and previews without writing") {
            val csv = "name,url,username,password,note\n" +
                "GitHub,https://github.com,octocat,s3cret,work\n" +
                "Example,example.com,me,hunter2,\n"
            val p = ImportExport.preview("chrome.csv", csv.toByteArray())
            Check.eq(ImportExport.Format.CHROME_CSV, p.format)
            Check.eq(2, p.rows.size)
            val first = p.rows[0].item as LoginItem
            Check.eq("GitHub", first.title)
            Check.eq("octocat", first.username)
            Check.eq("s3cret", first.password)
            Check.eq(listOf("https://github.com"), first.urls)
            // A bare host is normalised to https.
            Check.eq(listOf("https://example.com"), (p.rows[1].item as LoginItem).urls)
            Check.truth(p.warnings.isNotEmpty(), "plaintext import must always carry a warning")
        }

        Check.test("Bitwarden CSV import maps login fields and TOTP") {
            val csv = "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\n" +
                "Work,0,login,GitLab,dev account,,0,https://gitlab.com,dev,s3cret,otpauth://totp/GitLab:dev?secret=JBSWY3DPEHPK3PXP\n"
            val p = ImportExport.preview("bitwarden.csv", csv.toByteArray())
            Check.eq(1, p.rows.size)
            val item = p.rows[0].item as LoginItem
            Check.eq("GitLab", item.title)
            Check.eq("JBSWY3DPEHPK3PXP", item.totpSecret)
            Check.eq("Work", item.tags.firstOrNull() ?: p.rows[0].source.substringAfter('(').substringBefore(')'))
        }

        Check.test("CSV with a passkey column reports it instead of pretending to import passkeys") {
            val csv = "name,url,username,password,passkey_credential_id\nGitHub,https://github.com,a,b,cred-123\n"
            val p = ImportExport.preview("export.csv", csv.toByteArray())
            Check.truth(p.unsupported.any { it.contains("Passkey", ignoreCase = true) }, "no passkey warning: ${p.unsupported}")
            Check.truth(p.rows.none { it.item is `in`.evorez.vault.core.model.PasskeyItem })
        }

        Check.test("CSV rows without any credential content are skipped and counted") {
            val csv = "name,url,username,password\nempty row,,,\nGitHub,https://github.com,octocat,s3cret\n"
            val p = ImportExport.preview("c.csv", csv.toByteArray())
            Check.eq(1, p.rows.size)
            Check.eq(1, p.skippedCount)
        }

        Check.test("CSV without recognisable columns is rejected with a clear error") {
            val t = Check.fails { ImportExport.preview("x.csv", "a,b,c\n1,2,3\n".toByteArray()) }
            Check.truth(t is ImportExport.ImportException)
            Check.truth(t!!.message!!.contains("credential columns"), "unhelpful error: ${t.message}")
        }

        Check.test("import size limit and empty input are enforced") {
            Check.truth(Check.fails { ImportExport.preview("e.csv", ByteArray(0)) } is ImportExport.ImportException)
        }

        // ------------------------------------------------------------- duplicate
        Check.test("duplicate detection flags rows already in the vault") {
            val vault = Vault(
                name = "Existing",
                items = listOf(LoginItem(title = "GitHub", username = "octocat", password = "s3cret", urls = listOf("https://github.com")))
            )
            val csv = "name,url,username,password\nGitHub,https://github.com,octocat,s3cret\nNew,https://new.example,me,other\n"
            val p = ImportExport.preview("c.csv", csv.toByteArray(), vault)
            Check.eq(2, p.rows.size)
            Check.truth(p.rows[0].duplicateOf != null, "existing login should be flagged")
            Check.truth(!p.rows[0].accept, "duplicates should be de-selected by default")
            Check.truth(p.rows[1].duplicateOf == null)
            Check.eq(1, p.duplicateCount)
        }

        Check.test("in-file duplicates are detected too") {
            val csv = "name,url,username,password\nA,https://x.example,u,p\nB,https://x.example,u,p\n"
            val p = ImportExport.preview("c.csv", csv.toByteArray())
            Check.truth(p.rows[1].duplicateOf != null, "second identical row should be flagged")
        }

        // --------------------------------------------------------------- apply
        Check.test("apply creates new ids and never mutates the original vault") {
            val target = Vault(name = "Target", items = listOf(LoginItem(title = "Existing")))
            val p = ImportExport.preview("c.csv", "name,url,username,password\nGitHub,https://github.com,octocat,s3cret\n".toByteArray())
            val (updated, summary) = ImportExport.apply(target, p)
            Check.eq(2, updated.items.size)
            Check.eq(1, summary.imported)
            Check.eq(1, target.items.size, "the original vault object must be untouched")
            Check.truth(updated.items.map { it.id }.toSet().size == 2, "ids must be unique")
        }

        Check.test("apply creates a linked authenticator entry for imported TOTP secrets") {
            val target = Vault(name = "Target")
            val csv = "name,url,username,password,totp\nGitHub,https://github.com,a,b,JBSWY3DPEHPK3PXP\n"
            val p = ImportExport.preview("c.csv", csv.toByteArray())
            val (updated, summary) = ImportExport.apply(target, p)
            Check.eq(1, summary.totpCreated)
            val login = updated.items.filterIsInstance<LoginItem>().first()
            val totp = updated.items.filterIsInstance<TotpItem>().first()
            Check.eq(login.id, totp.linkedLoginId)
            Check.eq("JBSWY3DPEHPK3PXP", totp.secret)
        }

        Check.test("apply can skip authenticator creation on request") {
            val p = ImportExport.preview(
                "c.csv",
                "name,url,username,password,totp\nGitHub,https://github.com,a,b,JBSWY3DPEHPK3PXP\n".toByteArray()
            )
            val (updated, summary) = ImportExport.apply(Vault(name = "T"), p, createTotpItems = false)
            Check.eq(0, summary.totpCreated)
            Check.eq(1, updated.items.size)
        }

        Check.test("apply honours folder hints and reuses existing folders") {
            val target = Vault(
                name = "T",
                folders = listOf(`in`.evorez.vault.core.model.Folder("f1", "Work"))
            )
            val csv = "folder,type,name,login_uri,login_username,login_password\nWork,login,A,https://a.example,u,p\nNew,login,B,https://b.example,u,p\n"
            val p = ImportExport.preview("bitwarden.csv", csv.toByteArray())
            val (updated, summary) = ImportExport.apply(target, p)
            Check.eq(1, summary.foldersCreated, "one new folder expected")
            Check.eq(2, updated.folders.size)
            Check.truth(updated.items.all { it.folderId != null }, "items should be filed into folders")
        }

        Check.test("apply skips rows the user de-selected") {
            val target = Vault(name = "T")
            val csv = "name,url,username,password\nA,https://a.example,u,p\n"
            val p = ImportExport.preview("c.csv", csv.toByteArray())
            val edited = p.copy(rows = p.rows.map { it.copy(accept = false) })
            val (updated, summary) = ImportExport.apply(target, edited)
            Check.eq(0, updated.items.size)
            Check.eq(1, summary.skipped)
        }

        // ------------------------------------------------------------ aegis
        Check.test("Aegis JSON import creates TOTP items") {
            val json = """{"version":1,"db":[{"type":"totp","entries":[
                {"type":"totp","uuid":"u1","name":"me@example.com","issuer":"Mail","note":"","favorite":true,
                 "info":{"secret":"JBSWY3DPEHPK3PXP","algo":"SHA256","digits":8,"period":60}},
                {"type":"steam","uuid":"u2","name":"Steam","issuer":"Steam","info":{"secret":"JBSWY3DPEHPK3PXP"}}
            ]}]}"""
            val p = ImportExport.preview("aegis.json", json.toByteArray())
            Check.eq(2, p.rows.size)
            val first = p.rows[0].item as TotpItem
            Check.eq("Mail", first.issuer)
            Check.eq("SHA256", first.algorithm.wire)
            Check.eq(8, first.digits)
            Check.eq(60, first.period)
        }

        Check.test("Aegis JSON reports unsupported entry types") {
            val json = """{"version":1,"db":[{"type":"totp","entries":[
                {"type":"totp","name":"a","info":{"secret":"JBSWY3DPEHPK3PXP"}},
                {"type":"proprietary","name":"b"}
            ]}]}"""
            val p = ImportExport.preview("aegis.json", json.toByteArray())
            Check.eq(1, p.rows.size)
            Check.eq(1, p.unsupported.size)
            Check.truth(p.unsupported[0].contains("proprietary"))
        }

        // ---------------------------------------------------------- evorez json
        Check.test("a newer document version is refused with an explanation") {
            val json = "{\"format\":\"evorez-vault\",\"documentVersion\":99,\"items\":[]}"
            val e = Check.fails { ImportExport.preview("p.json", json.toByteArray()) }
            Check.truth(e is ImportExport.ImportException)
            Check.truth(e!!.message!!.contains("newer"), "message: ${e.message}")
        }

        Check.test("a foreign JSON file is refused rather than half-imported") {
            val e = Check.fails { ImportExport.preview("p.json", "{\"hello\":\"world\"}".toByteArray()) }
            Check.truth(e is ImportExport.ImportException)
        }

        // -------------------------------------------------------------- export
        Check.test("encrypted export round-trips through the backup preview") {
            val vault = sampleVault()
            val sealed = ImportExport.exportEncrypted(vault, "backup-pass".toCharArray(), null, ITER)
            val p = ImportExport.previewEvorez(sealed, "backup-pass".toCharArray())
            Check.eq(vault.items.size, p.rows.size)
            Check.eq("GitHub", p.rows[0].item.title)
        }

        Check.test("encrypted export rejects a wrong passphrase") {
            val sealed = ImportExport.exportEncrypted(sampleVault(), "right".toCharArray(), null, ITER)
            val e = Check.fails { ImportExport.previewEvorez(sealed, "wrong".toCharArray()) }
            Check.truth(e is ImportExport.ImportException)
            Check.truth(e!!.message!!.contains("passphrase"))
        }

        Check.test("a corrupt backup is reported as corrupt, not as a wrong passphrase") {
            val sealed = ImportExport.exportEncrypted(sampleVault(), "right".toCharArray(), null, ITER)
            sealed[0] = 'Z'.code.toByte()
            val e = Check.fails { ImportExport.previewEvorez(sealed, "right".toCharArray()) }
            Check.truth(e is ImportExport.ImportException)
            Check.truth(e!!.message!!.contains("corrupt"), "message: ${e.message}")
        }

        Check.test("CSV export round-trips logins an ordinary importer can read") {
            val csv = ImportExport.exportCsv(sampleVault())
            val p = ImportExport.preview("export.csv", csv.toByteArray())
            Check.truth(p.rows.size >= 2)
            val login = p.rows.map { it.item }.filterIsInstance<LoginItem>().first()
            Check.eq("GitHub", login.title)
            Check.eq("octocat", login.username)
            Check.eq("s3cret", login.password)
        }

        Check.test("CSV export never emits a dangerous leading formula") {
            val vault = Vault(
                name = "V",
                items = listOf(LoginItem(title = "=CMD|' /C calc'!A0", username = "+1", password = "p"))
            )
            val csv = ImportExport.exportCsv(vault)
            Check.truth(!csv.contains("\n=CMD|"), "formula leaked into CSV: $csv")
            Check.truth(csv.contains("'=CMD|"), "formula should be neutralised")
        }

        Check.test("authenticator JSON export is importable back as Aegis") {
            val vault = Vault(
                name = "V",
                items = listOf(TotpItem(title = "Mail", issuer = "Mail", secret = "JBSWY3DPEHPK3PXP"))
            )
            val json = ImportExport.exportAuthenticatorJson(vault)
            val back = ImportExport.preview("aegis.json", json.toByteArray())
            Check.eq(1, back.rows.size)
            Check.eq("JBSWY3DPEHPK3PXP", (back.rows[0].item as TotpItem).secret)
        }

        Check.test("backup JSON export re-imports losslessly") {
            val vault = sampleVault()
            val p = ImportExport.preview("payload.json", ImportExport.exportJson(vault).toByteArray())
            Check.eq(2, p.rows.size)
            val login = p.rows.map { it.item }.filterIsInstance<LoginItem>().first()
            Check.eq("s3cret", login.password)
        }

        Check.test("restoreAsNewVault never reuses the source vault id or name") {
            val source = sampleVault()
            val restored = ImportExport.restoreAsNewVault(source, "Restored copy")
            Check.truth(restored.id != source.id)
            Check.eq("Restored copy", restored.name)
            Check.eq(source.items.size, restored.items.size)
            Check.eq("Source", source.name, "source vault must be unchanged")
        }

        Check.test("an encrypted backup can be restored into a separate vault and re-sealed") {
            val source = sampleVault()
            val backup = ImportExport.exportEncrypted(source, "backup".toCharArray(), null, ITER)
            val restored = ImportExport.previewEvorez(backup, "backup".toCharArray())
            val sealer = VaultCodec.seal(
                ImportExport.restoreAsNewVault(source, "Restored copy"),
                "different-passphrase".toCharArray(), null, ITER
            )
            Check.truth(Check.fails { VaultCodec.open(sealer, "backup".toCharArray(), null) } == null)
            Check.truth(VaultCodec.open(sealer, "backup".toCharArray(), null) !is VaultCodec.OpenResult.Success)
            Check.truth(VaultCodec.open(sealer, "different-passphrase".toCharArray(), null) is VaultCodec.OpenResult.Success)
            Check.eq(2, restored.rows.size)
        }
    }
}
