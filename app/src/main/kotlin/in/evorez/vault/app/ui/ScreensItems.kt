package `in`.evorez.vault.app.ui

import `in`.evorez.vault.app.ui.design.nimbusBackButton
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.auth.Otp
import `in`.evorez.vault.core.model.CustomField
import `in`.evorez.vault.core.model.DevProjectItem
import `in`.evorez.vault.core.model.FileItem
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.NoteKind
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.VaultItem
import `in`.evorez.vault.core.model.now
import `in`.evorez.vault.core.session.ClipboardGuard
import `in`.evorez.vault.app.ui.design.Icon
import `in`.evorez.vault.app.ui.design.IconView
import `in`.evorez.vault.app.ui.design.Material
import `in`.evorez.vault.app.ui.design.NimbusChip
import `in`.evorez.vault.app.ui.design.SecureInput
import `in`.evorez.vault.app.ui.design.nimbusCard
import `in`.evorez.vault.app.ui.design.nimbusIconButton
import `in`.evorez.vault.app.ui.design.nimbusPrimaryButton
import `in`.evorez.vault.app.ui.design.nimbusSecondaryButton
import `in`.evorez.vault.app.ui.design.nimbusSwitchRow
import `in`.evorez.vault.app.ui.design.safeAreaSpacer

/** Clipboard guard shared by every "copy" action in the app. */
val clipboardGuard = ClipboardGuard()

/** Copies a secret to the clipboard and schedules an automatic clear. */
fun VaultApp.copySecret(label: String, value: String) {
    val app = this
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText(label, value))
    clipboardGuard.copy()
    record(AuditLog.Event.PASSWORD_COPIED, label)
    val secs = clipboardGuard.clearAfterMillis / 1000
    toast("Copied — clears in ${secs}s")
    // Motion 28/29: a NIMBUS confirmation pill slides in over the content and
    // counts the clipboard guard down while the secret is armed.
    overlayLayer()?.presentCountdownPill("Copied", secs.toInt())
    // Schedule the wipe.
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        if (clipboardGuard.shouldClear()) {
            val clip = cm?.primaryClip
            if (clip != null && clip.itemCount > 0 && clip.getItemAt(0).text?.toString() == value) {
                cm.setPrimaryClip(ClipData.newPlainText("", ""))
            }
            clipboardGuard.markCleared()
        }
    }, clipboardGuard.clearAfterMillis)
}

/** A picker for creating a new item. */
fun VaultApp.showNewItemPicker(frame: FrameLayout) {
    val app = this
    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
        addView(column())
    }
    frame.addView(scroll)
    val col = scroll.getChildAt(0) as LinearLayout
    col.addView(safeAreaSpacer(8f))
    val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    head.addView(Text.title(this, "New item", 24f).also { it.layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
    head.addView(nimbusIconButton(this, Icon.CLOSE, sizeDp = 38f) { goHome() })
    col.addView(head)
    col.addView(spacer(4f))
    col.addView(Text.body(this, "Everything you add here is encrypted inside the vault.", 13f, Ui.Colors.textTertiary))
    col.addView(spacer(18f))
    for ((icon, title, sub, action) in listOf(
        Quad(Icon.KEY, "Login", "Username, password, URL, TOTP and notes", { render { showItemEditor(it, "new:login") } }),
        Quad(Icon.NOTE, "Note", "Encrypted note with kinds and version history", { render { showNoteEditor(it, null) } }),
        Quad(Icon.AUTHENTICATOR, "Authenticator", "TOTP, HOTP or Steam code", { render { showItemEditor(it, "new:totp") } }),
        Quad(Icon.TERMINAL, "Developer project", "Secrets, signing profiles, recovery instructions", { render { showItemEditor(it, "new:dev") } }),
        Quad(Icon.FILE, "File", "Attach an encrypted file", { render { showItemEditor(it, "new:file") } })
    )) {
        col.addView(card(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val plate = FrameLayout(app).apply {
                background = Material.plate(app, Ui.Colors.accentMuted, 42f, 13f)
                layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 42f), Ui.dp(app, 42f))
            }
            plate.addView(IconView(app).apply {
                this.icon = icon; tint = Ui.Colors.accent; weightDp = 2f
            }, FrameLayout.LayoutParams(Ui.dp(app, 20f), Ui.dp(app, 20f), Gravity.CENTER))
            addView(plate)
            val textCol = LinearLayout(app).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(app, 14f) }
            }
            textCol.addView(Text.title(app, title, 16f))
            textCol.addView(spacer(2f))
            textCol.addView(Text.body(app, sub, 12.5f))
            addView(textCol)
            addView(IconView(app).apply {
                this.icon = Icon.CHEVRON_RIGHT; tint = Ui.Colors.textTertiary; weightDp = 1.8f
            }, LinearLayout.LayoutParams(Ui.dp(app, 16f), Ui.dp(app, 16f)))
        }).also {
            it.setOnClickListener { action() }
        })
        col.addView(spacer(10f))
    }
    col.addView(spacer(6f))
    col.addView(nimbusSecondaryButton(this, "Cancel") { goHome() }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

/** Generic item editor; handles creation ("new:type") and editing by id. */
fun VaultApp.showItemEditor(frame: FrameLayout, itemId: String) {
    val app = this
    val vault = vault ?: return
    val creating = itemId.startsWith("new:")
    val existing: VaultItem? = if (creating) null else vault.find(itemId)
    val type = when {
        creating -> itemId.removePrefix("new:")
        existing is LoginItem -> "login"
        existing is TotpItem -> "totp"
        existing is DevProjectItem -> "dev"
        existing is FileItem -> "file"
        existing is NoteItem -> "note"
        else -> "login"
    }

    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
        addView(column())
    }
    frame.addView(scroll)
    val col = scroll.getChildAt(0) as LinearLayout

    col.addView(safeAreaSpacer(8f))
    val editorHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    val editorHeadCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }
    editorHeadCol.addView(Text.label(this, if (creating) "New" else "Edit"))
    editorHeadCol.addView(spacer(4f))
    editorHeadCol.addView(Text.title(this, when (type) { "login" -> "Login"; "totp" -> "Authenticator entry"; "dev" -> "Developer project"; "file" -> "File"; else -> "Note" }, 22f))
    editorHead.addView(editorHeadCol)
    editorHead.addView(nimbusIconButton(this, Icon.CLOSE, sizeDp = 38f) { goHome() })
    col.addView(editorHead)
    col.addView(spacer(16f))

    val titleField = field("Title", existing?.title ?: "")
    col.addView(titleField); col.addView(spacer(10f))

    when (type) {
        "login" -> {
            val login = existing as? LoginItem
            val userField = field("Username", login?.username ?: "")
            val emailField = field("Email", login?.email ?: "")
            val secure = SecureInput(this, "Password", login?.password ?: "")
            val passField = secure.field
            val urlField = field("Website URL", login?.urls?.firstOrNull() ?: "")
            val totpField = field("Authenticator secret (base32, optional)", login?.totpSecret ?: "")
            val notesField = field("Notes", login?.notes ?: "", multiline = true)
            col.addView(userField); col.addView(spacer(10f))
            col.addView(emailField); col.addView(spacer(10f))
            col.addView(secure, LinearLayout.LayoutParams(-1, -2)); col.addView(spacer(6f))
            col.addView(secondaryButton("Generate strong password") {
                val generated = `in`.evorez.vault.core.gen.PasswordGenerator.strongPassword(20)
                passField.setText(generated)
                toast("Generated 20-character password")
            }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
            col.addView(spacer(6f))
            col.addView(secondaryButton("Open generator") {
                showGeneratorSheet { chosen -> passField.setText(chosen) }
            }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
            col.addView(spacer(10f))
            col.addView(urlField); col.addView(spacer(10f))
            col.addView(totpField); col.addView(spacer(10f))
            col.addView(notesField); col.addView(spacer(16f))

            col.addView(primaryButton("Save login") {
                val old = login?.password ?: ""
                val newPass = passField.text.toString()
                val history = if (old.isNotEmpty() && old != newPass) {
                    `in`.evorez.vault.core.audit.PasswordHealth.withHistory(login?.passwordHistory ?: emptyList(), old)
                } else login?.passwordHistory ?: emptyList()
                val item = (login ?: LoginItem()).copy(
                    title = titleField.text.toString().ifEmpty { "Untitled login" },
                    username = userField.text.toString(),
                    email = emailField.text.toString(),
                    password = newPass,
                    urls = listOfNotNull(urlField.text.toString().takeIf { it.isNotBlank() }),
                    totpSecret = totpField.text.toString().ifBlank { null },
                    notes = notesField.text.toString(),
                    passwordHistory = history,
                    modifiedAt = now()
                )
                upsert(item)
                record(if (creating) AuditLog.Event.ITEM_CREATED else AuditLog.Event.ITEM_UPDATED, item.title)
                goHome(1)
            }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        }
        "totp" -> {
            val totp = existing as? TotpItem
            val issuerField = field("Issuer", totp?.issuer ?: "")
            val secretField = field("Secret (base32)", totp?.secret ?: "")
            val digitsField = field("Digits (6-8)", (totp?.digits ?: 6).toString())
            val periodField = field("Period seconds", (totp?.period ?: 30).toString())
            col.addView(issuerField); col.addView(spacer(10f))
            col.addView(secretField); col.addView(spacer(10f))
            col.addView(digitsField); col.addView(spacer(10f))
            col.addView(periodField); col.addView(spacer(16f))

            col.addView(primaryButton("Save authenticator entry") {
                val secret = secretField.text.toString().replace(" ", "").uppercase()
                if (!`in`.evorez.vault.core.auth.Otp.isValidSecret(secret)) {
                    toast("That is not a valid base32 secret")
                } else {
                    val item = (totp ?: TotpItem()).copy(
                        title = titleField.text.toString().ifEmpty { issuerField.text.toString().ifEmpty { "Authenticator" } },
                        issuer = issuerField.text.toString(),
                        secret = secret,
                        digits = digitsField.text.toString().toIntOrNull()?.coerceIn(6, 8) ?: 6,
                        period = periodField.text.toString().toIntOrNull()?.coerceIn(5, 300) ?: 30,
                        modifiedAt = now()
                    )
                    upsert(item)
                    record(AuditLog.Event.ITEM_CREATED, item.title)
                    goHome(1)
                }
            }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        }
        "dev" -> {
            val dev = existing as? DevProjectItem
            val pkgField = field("Package name", dev?.packageName ?: "")
            val repoField = field("Repository URL", dev?.repositoryUrl ?: "")
            val secretsField = field("Development secrets (NAME=value, one per line)", dev?.developmentSecrets?.joinToString("\n") { it.name + "=" + it.value } ?: "", multiline = true)
            val recoveryField = field("Recovery instructions", dev?.recoveryInstructions ?: "", multiline = true)
            col.addView(pkgField); col.addView(spacer(10f))
            col.addView(repoField); col.addView(spacer(10f))
            col.addView(secretsField); col.addView(spacer(10f))
            col.addView(recoveryField); col.addView(spacer(16f))

            col.addView(primaryButton("Save project") {
                val secrets = secretsField.text.toString().lines().filter { it.contains('=') }.map { line ->
                    CustomField(line.substringBefore('=').trim(), line.substringAfter('=').trim(), protected = true)
                }
                val item = (dev ?: DevProjectItem()).copy(
                    title = titleField.text.toString().ifEmpty { "Untitled project" },
                    packageName = pkgField.text.toString().ifBlank { null },
                    repositoryUrl = repoField.text.toString().ifBlank { null },
                    developmentSecrets = secrets,
                    recoveryInstructions = recoveryField.text.toString(),
                    modifiedAt = now()
                )
                upsert(item)
                record(AuditLog.Event.ITEM_CREATED, item.title)
                goHome(1)
            }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        }
        "file" -> {
            val file = existing as? FileItem
            col.addView(Text.body(this, "Attachments are stored inside the encrypted vault container. Pick a file to attach it.", 13f))
            col.addView(spacer(12f))
            val nameLabel = Text.body(this, file?.attachment?.fileName ?: "No file attached", 13f, Ui.Colors.textSecondary)
            col.addView(nameLabel)
            col.addView(spacer(12f))
            col.addView(secondaryButton("Choose file") { pickAttachmentForNewFile() }.also {
                it.layoutParams = LinearLayout.LayoutParams(-1, -2)
            })
            col.addView(spacer(16f))
            col.addView(primaryButton("Save file entry") {
                val pending = pendingAttachment
                if (pending == null) {
                    toast("Choose a file first")
                } else {
                    val item = (file ?: FileItem()).copy(
                        title = titleField.text.toString().ifEmpty { pending.fileName },
                        attachment = pending,
                        modifiedAt = now()
                    )
                    pendingAttachment = null
                    upsert(item)
                    record(AuditLog.Event.ITEM_CREATED, item.title)
                    goHome(1)
                }
            }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        }
        else -> {
            // Notes route to the dedicated editor.
            render { showNoteEditor(it, existing?.id) }
            return
        }
    }

    // Additional actions for existing items
    if (!creating && existing != null) {
        col.addView(spacer(12f))
        fun actionRow(icon: Icon, label: String, tint: Int = Ui.Colors.textPrimary, onClick: () -> Unit) {
            col.addView(nimbusSecondaryButton(this, label, tint = tint) { onClick() }.also {
                it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) }
            })
        }
        if (existing is LoginItem) {
            actionRow(Icon.COPY, "Copy password") {
                if (existing.password.isEmpty()) toast("No password stored") else copySecret(existing.title, existing.password)
            }
        }
        val favLabel = if (existing.favorite) "Remove from favourites" else "Add to favourites"
        actionRow(if (existing.favorite) Icon.STAR else Icon.STAR_FILLED, favLabel) {
            edit { v -> v.copy(items = v.items.map { if (it.id == existing.id) toggleFavorite(it) else it }) }
            rerender()
        }
        actionRow(Icon.TRASH, "Delete", tint = Ui.Colors.danger) {
            edit { v -> v.copy(items = v.items.filter { it.id != existing.id }) }
            record(AuditLog.Event.ITEM_DELETED, existing.title)
            goHome(1)
        }
    }
    col.addView(spacer(10f))
    col.addView(nimbusSecondaryButton(this, "Cancel") { goHome() }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(24f))
}

fun toggleFavorite(item: VaultItem): VaultItem = when (item) {
    is LoginItem -> item.copy(favorite = !item.favorite)
    is NoteItem -> item.copy(favorite = !item.favorite)
    is TotpItem -> item.copy(favorite = !item.favorite)
    is DevProjectItem -> item.copy(favorite = !item.favorite)
    is FileItem -> item.copy(favorite = !item.favorite)
    is `in`.evorez.vault.core.model.PasskeyItem -> item.copy(favorite = !item.favorite)
}

/** Inserts or replaces an item, updating modifiedAt and revision. */
fun VaultApp.upsert(item: VaultItem) {
    val app = this
    val vault = vault ?: return
    val exists = vault.items.any { it.id == item.id }
    val updatedItems = if (exists) vault.items.map { if (it.id == item.id) item else it } else vault.items + item
    val ok = edit { it.copy(items = updatedItems) }
    if (!ok) toast("Could not save — check storage")
}

// ------------------------------------------------------------- note editor

var pendingAttachment: `in`.evorez.vault.core.model.Attachment? = null
var pendingAttachmentBytes: ByteArray? = null
var pendingAttachmentName: String = ""

fun VaultApp.pickAttachmentForNewFile() {
    val app = this
    val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(android.content.Intent.CATEGORY_OPENABLE)
        type = "*/*"
    }
    @Suppress("DEPRECATION")
    launchExternalPicker(intent, REQUEST_PICK_ATTACHMENT)
}

const val REQUEST_PICK_ATTACHMENT = 4201

fun VaultApp.showNoteEditor(frame: FrameLayout, noteId: String?) {
    val app = this
    val vault = vault ?: return
    val existing = noteId?.let { vault.find(it) } as? NoteItem

    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
        addView(column())
    }
    frame.addView(scroll)
    val col = scroll.getChildAt(0) as LinearLayout

    col.addView(safeAreaSpacer(8f))
    val noteHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    val noteHeadCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }
    noteHeadCol.addView(Text.label(this, if (existing == null) "New note" else "Edit note"))
    noteHeadCol.addView(spacer(4f))
    noteHeadCol.addView(Text.title(this, if (existing == null) "Write" else "Note", 22f))
    noteHead.addView(noteHeadCol)
    noteHead.addView(nimbusIconButton(this, Icon.CLOSE, sizeDp = 38f) { goHome() })
    col.addView(noteHead)
    col.addView(spacer(14f))

    val titleField = field("Title", existing?.title ?: "")
    col.addView(titleField); col.addView(spacer(10f))

    val kindField = field("Kind (plain, markdown, checklist, code, secure)", existing?.kind?.wire ?: "plain")
    col.addView(kindField); col.addView(spacer(10f))

    val contentField = field("Write your note…", existing?.content ?: "", multiline = true)
    contentField.minLines = 8
    col.addView(contentField); col.addView(spacer(6f))

    val counter = Text.body(this, "0 words · 0 characters", 11.5f, Ui.Colors.textTertiary)
    col.addView(counter)
    contentField.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(s: android.text.Editable?) {
            val text = s?.toString() ?: ""
            val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
            counter.text = "$words words · ${text.length} characters"
        }
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
    })
    col.addView(spacer(12f))

    // Formatting helpers append markdown syntax around the current text.
    val formatRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    fun formatButton(label: String, prefix: String, suffix: String) {
        val b = NimbusChip(app, label.trim(), false)
        b.text = label
        b.setOnClickListener {
            val current = contentField.text.toString()
            contentField.setText(prefix + current + suffix)
            contentField.setSelection(contentField.text.length)
        }
        formatRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply {
            if (formatRow.childCount > 0) marginStart = Ui.dp(app, 6f)
        })
    }
    formatButton("B", "**", "**")
    formatButton("I", "_", "_")
    formatButton("# ", "# ", "")
    formatButton("- [ ] ", "- [ ] ", "")
    col.addView(formatRow)
    col.addView(spacer(14f))

    val pinSwitch = `in`.evorez.vault.app.ui.design.NimbusSwitch(this).apply {
        text = "Pin this note"
        isChecked = existing?.pinned ?: false
    }
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(Text.title(app, "Pin this note", 14.5f).apply {
            typeface = Ui.typeface(560)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        addView(pinSwitch)
    }))
    col.addView(spacer(12f))

    col.addView(primaryButton("Save note") {
        val kind = NoteKind.fromWire(kindField.text.toString().trim().lowercase().ifEmpty { "plain" })
        val now = now()
        val history = existing?.let { old ->
            if (old.content != contentField.text.toString()) {
                (old.versionHistory + `in`.evorez.vault.core.model.NoteVersion(old.content, old.modifiedAt)).takeLast(10)
            } else old.versionHistory
        } ?: emptyList()
        val item = (existing ?: NoteItem()).copy(
            title = titleField.text.toString().ifEmpty { "Untitled note" },
            kind = kind,
            content = contentField.text.toString(),
            pinned = pinSwitch.isChecked,
            versionHistory = history,
            modifiedAt = now
        )
        if (item is `in`.evorez.vault.core.model.NoteItem) {
            upsert(item)
            record(if (existing == null) AuditLog.Event.ITEM_CREATED else AuditLog.Event.ITEM_UPDATED, item.title)
            goHome(2)
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))

    if (existing != null && existing.versionHistory.isNotEmpty()) {
        col.addView(Text.label(this, "Version history (${existing.versionHistory.size})"))
        col.addView(spacer(8f))
        for ((i, v) in existing.versionHistory.takeLast(3).reversed().withIndex()) {
            col.addView(card(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(Text.body(app, "v${existing.versionHistory.size - i} · ${relativeTime(v.savedAt)}", 11.5f, Ui.Colors.textTertiary))
                addView(spacer(4f))
                addView(Text.body(app, v.content.take(160), 12.5f))
            }).also { it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) } })
        }
        col.addView(spacer(8f))
    }

    col.addView(nimbusSecondaryButton(this, "Cancel") { goHome() }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(24f))
}

/** Authenticator screen with live codes and a countdown. */
/**
 * Bulk selection screen.  The user ticks items, then applies one action to
 * every selection through [VaultOps].
 */
fun VaultApp.showBulkActions(frame: FrameLayout) {
    val vault = vault ?: return
    val col = column()
    frame.addView(android.widget.ScrollView(this).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        setBackgroundColor(0x00000000)
        addView(col)
    })
    val selected = HashSet<String>()

    col.addView(Text.label(this, "Bulk actions"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Select items", 22f))
    col.addView(spacer(14f))

    for (item in vault.active()) {
        val box = android.widget.CheckBox(this).apply {
            text = item.title.ifEmpty { "(untitled)" }
            textSize = 14.5f
            setTextColor(Ui.Colors.textPrimary)
            setOnCheckedChangeListener { _, checked ->
                if (checked) selected += item.id else selected -= item.id
            }
        }
        col.addView(card(box))
        col.addView(spacer(8f))
    }
    col.addView(spacer(8f))

    val folderField = field("Move to folder (blank = no folder)")
    val tagField = field("Tags to add (comma separated)")
    col.addView(folderField); col.addView(spacer(8f))
    col.addView(tagField); col.addView(spacer(14f))

    fun apply(label: String, block: (Vault) -> Vault) {
        col.addView(secondaryButton(label) {
            if (selected.isEmpty()) {
                toast("Select at least one item")
                return@secondaryButton
            }
            val updated = block(vault)
            this.vault = updated
            if (saveVault()) {
                record(AuditLog.Event.ITEM_UPDATED, "$label (${selected.size} items)")
                toast("$label: ${selected.size} item(s)")
                goHome(1)
            } else {
                toast("Could not save")
            }
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(this@showBulkActions, 8f) } })
    }

    apply("Move to folder") { v ->
        val name = folderField.text.toString().trim()
        val folderId = v.folders.firstOrNull { it.name.equals(name, ignoreCase = true) }?.id
        `in`.evorez.vault.core.ops.VaultOps.moveToFolder(v, selected, folderId)
    }
    apply("Add tags") { v ->
        `in`.evorez.vault.core.ops.VaultOps.addTags(v, selected, tagField.text.toString().split(','))
    }
    apply("Favourite") { v -> `in`.evorez.vault.core.ops.VaultOps.setFavorite(v, selected, true) }
    apply("Pin") { v -> `in`.evorez.vault.core.ops.VaultOps.setPinned(v, selected, true) }
    apply("Archive") { v -> `in`.evorez.vault.core.ops.VaultOps.setArchived(v, selected, true) }
    apply("Move to trash") { v -> `in`.evorez.vault.core.ops.VaultOps.setTrashed(v, selected, true) }
    col.addView(spacer(6f))
    col.addView(secondaryButton("Back") { goHome(1) }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}

/** Developer project detail with certificate/keystore inspection. */
fun VaultApp.showDevProject(frame: FrameLayout, itemId: String) {
    val vault = vault ?: return
    val project = vault.find(itemId) as? DevProjectItem ?: run {
        goHome(1)
        return
    }
    val col = column()
    frame.addView(android.widget.ScrollView(this).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        setBackgroundColor(0x00000000)
        addView(col)
    })

    col.addView(nimbusBackButton(this, "Back") { goHome(1) })
    col.addView(spacer(14f))
    col.addView(Text.label(this, "Developer project"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, project.title, 22f))
    col.addView(spacer(10f))
    col.addView(card(Text.body(this, project.packageName ?: "no package name", 12.5f, Ui.Colors.textSecondary)))
    col.addView(spacer(16f))

    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.label(this@showDevProject, "Secrets"))
        addView(spacer(6f))
        if (project.developmentSecrets.isEmpty() && project.productionSecrets.isEmpty()) {
            addView(Text.body(this@showDevProject, "No secrets stored for this project yet.", 13f))
        } else {
            for (f in project.developmentSecrets + project.productionSecrets) {
                addView(Text.body(this@showDevProject, "${f.name} = ••••••••", 13f))
                addView(spacer(2f))
            }
        }
    }))
    col.addView(spacer(12f))

    col.addView(Text.label(this, "Certificates (${project.certificates.size})"))
    col.addView(spacer(8f))
    for (cert in project.certificates) {
        val days = `in`.evorez.vault.core.cert.CertificateInspector.daysUntilExpiry(cert)
        col.addView(card(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(Text.title(this@showDevProject, cert.owner, 13.5f))
            addView(spacer(4f))
            addView(Text.body(this@showDevProject, "SHA-256 ${cert.sha256}", 11f, Ui.Colors.textTertiary))
            addView(spacer(4f))
            addView(Text.body(this@showDevProject,
                if (days < 0) "EXPIRED ${-days} day(s) ago" else "Valid for $days more day(s)",
                12.5f, if (days < 0) Ui.Colors.danger else Ui.Colors.textSecondary))
        }).also { it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(this@showDevProject, 8f) } })
    }

    col.addView(secondaryButton("Inspect a certificate or keystore file") {
        pendingDevProjectId = project.id
        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        launchExternalPicker(intent, REQUEST_PICK_CERT)
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(14f))

    if (project.recoveryInstructions.isNotBlank()) {
        col.addView(Text.label(this, "Recovery instructions"))
        col.addView(spacer(6f))
        col.addView(Text.body(this, project.recoveryInstructions, 13f))
        col.addView(spacer(14f))
    }

    col.addView(secondaryButton("Back") { goHome(1) }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}

var pendingDevProjectId: String? = null
const val REQUEST_PICK_CERT = 4401
const val REQUEST_PICK_PHOTO_QR = 4501
const val REQUEST_PICK_OTP_IMPORT = 4502
const val REQUEST_PICK_KEYSTORE_PASSWORD = 4402

fun VaultApp.showKeystorePasswordPrompt(frame: FrameLayout) {
    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
        addView(column())
    }
    frame.addView(scroll)
    val col = scroll.getChildAt(0) as LinearLayout
    col.addView(Text.label(this, "Keystore"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Unlock keystore to read metadata", 20f))
    col.addView(spacer(6f))
    col.addView(Text.body(this, "The password is used once, in memory, to read the certificate. It is not stored and the keystore is not modified.", 13f))
    col.addView(spacer(14f))
    val passField = field("Keystore password", password = true)
    col.addView(passField); col.addView(spacer(12f))
    col.addView(primaryButton("Read metadata") {
        val bytes = `in`.evorez.vault.app.ui.pendingCertBytes
        if (bytes == null) { goHome(1); return@primaryButton }
        val entries = `in`.evorez.vault.core.cert.CertificateInspector.inspectKeystore(bytes, passField.text.toString().toCharArray())
        if (entries.isEmpty()) {
            toast("Wrong password or unsupported keystore")
        } else {
            storeCertificates(entries.map { it.meta }, pendingDevProjectId)
            `in`.evorez.vault.app.ui.pendingCertBytes = null
            toast("Imported ${entries.size} certificate(s)")
            goHome(1)
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Cancel") { `in`.evorez.vault.app.ui.pendingCertBytes = null; goHome(1) }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
}

var pendingCertBytes: ByteArray? = null

fun VaultApp.storeCertificates(list: List<`in`.evorez.vault.core.model.CertificateMeta>, projectId: String?) {
    if (projectId == null || list.isEmpty()) return
    edit { v ->
        v.copy(items = v.items.map { item ->
            if (item is DevProjectItem && item.id == projectId) {
                item.copy(certificates = item.certificates + list, modifiedAt = now())
            } else item
        })
    }
}
