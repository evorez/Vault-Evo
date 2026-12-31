package `in`.evorez.vault.app.ui

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.core.model.ItemType
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.VaultItem

/**
 * The main app shell: a content area plus the five-tab glass navigation bar and
 * a contextual creation button.
 */
fun VaultApp.showShell(frame: FrameLayout) {
    val app = this
    markOnShell()
    val outer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Ui.Colors.background)
    }
    // The tab content lives inside an overlay FrameLayout so the floating
    // creation button can sit on top of it. `content` is attached exactly once,
    // to `overlay`; adding it to `outer` as well would throw "the specified
    // child already has a parent" on the second addView.
    val content = FrameLayout(this).apply {
        layoutParams = FrameLayout.LayoutParams(-1, -1)
    }

    // content area + floating action button overlay
    val overlay = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
    }
    overlay.addView(content)
    outer.addView(overlay)

    val nav = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(Ui.dp(app, 8f), Ui.dp(app, 8f), Ui.dp(app, 8f), Ui.dp(app, 10f))
        background = Ui.glass(app, 26f, if (Ui.Colors.mode == Ui.THEME_AMOLED) 0x14FFFFFF else 0x1AFFFFFF)
    }
    val tabs = listOf("Home", "Vault", "Notes", "Security", "Settings")
    val navButtons = ArrayList<TextView>()
    for ((index, label) in tabs.withIndex()) {
        val tv = TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 11.5f
            typeface = Ui.typeface(Typeface.BOLD)
            setPadding(Ui.dp(app, 4f), Ui.dp(app, 10f), Ui.dp(app, 4f), Ui.dp(app, 10f))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            press()
            setOnClickListener {
                if (tab != index) goHome(index)
            }
        }
        navButtons += tv
        nav.addView(tv)
    }
    outer.addView(nav)
    frame.addView(outer)

    // Contextual creation button.
    val fab = TextView(this).apply {
        text = "+"
        textSize = 26f
        gravity = Gravity.CENTER
        setTextColor(0xFF101018.toInt())
        background = Ui.accentPill(app, 26f)
        layoutParams = FrameLayout.LayoutParams(Ui.dp(app, 54f), Ui.dp(app, 54f), Gravity.END or Gravity.TOP).apply {
            setMargins(0, Ui.dp(app, 0f), Ui.dp(app, 18f), 0)
            topMargin = 0
        }
        press()
    }
    val fabOverlay = FrameLayout(this).apply {
        layoutParams = FrameLayout.LayoutParams(-1, -1)
        isClickable = false
    }
    fabOverlay.addView(fab)
    content.addView(fabOverlay)

    fun updateNav() {
        for ((i, tv) in navButtons.withIndex()) {
            tv.setTextColor(if (i == tab) Ui.Colors.accent else Ui.Colors.textTertiary)
            tv.alpha = if (i == tab) 1f else 0.8f
        }
    }

    fun renderTab() {
        updateNav()
        when (tab) {
            0 -> { fab.visibility = View.VISIBLE; fab.text = "+"; fab.setOnClickListener { render { showNewItemPicker(it) } }; renderHomeTab(content) }
            1 -> { fab.visibility = View.VISIBLE; fab.text = "+"; fab.setOnClickListener { render { showNewItemPicker(it) } }; renderVaultTab(content) }
            2 -> { fab.visibility = View.VISIBLE; fab.text = "+"; fab.setOnClickListener { render { showNoteEditor(it, null) } }; renderNotesTab(content) }
            3 -> { fab.visibility = View.GONE; renderSecurityTab(content) }
            else -> { fab.visibility = View.GONE; renderSettingsTab(content) }
        }
    }
    // Re-point rerender() at the tab renderer while the shell is displayed.
    tabRenderer = { renderTab() }
    renderTab()
}

/** Set by the shell so tab-level refreshes don't rebuild the navigation. */
var tabRenderer: () -> Unit = {}

/** Pull-to-refresh equivalent: re-render the current tab in place. */
fun VaultApp.refreshTab() {
    val app = this
    val f = tabRenderer
    if (session.state == `in`.evorez.vault.core.session.SessionManager.State.UNLOCKED) f()
}

fun VaultApp.tabContainer(frame: FrameLayout): ScrollView {
    val app = this
    // Remove any previous tab content but keep the FAB overlay (first child).
    while (frame.childCount > 1) frame.removeViewAt(frame.childCount - 1)
    return ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(Ui.Colors.background)
        addView(column())
        layoutParams = FrameLayout.LayoutParams(-1, -1)
        frame.addView(this)
    }
}

/** Home: greeting, vault selector, primary actions, favourites, backup state. */
fun VaultApp.renderHomeTab(frame: FrameLayout) {
    val app = this
    val scroll = tabContainer(frame)
    val col = scroll.getChildAt(0) as LinearLayout
    val vault = vault ?: return

    col.addView(Text.label(this, "Evorez Vault"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, vault.name, 28f))
    col.addView(spacer(4f))
    val lockLine = if (session.lockOnBackground) "Locks when you leave the app" else "Stays unlocked in the background"
    col.addView(Text.body(this, "${vault.items.size} items · $lockLine", 13f, Ui.Colors.textTertiary))
    col.addView(spacer(18f))

    // Quick actions
    val quick = row()
    fun action(label: String, onClick: () -> Unit) {
        val b = secondaryButton(label) { onClick() }
        b.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        quick.addView(b)
        quick.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 8f), 1) })
    }
    action("Lock") { lock() }
    action("Backup") { backupNow() }
    action("Authenticator") { render { showAuthenticator(it) } }
    col.addView(quick)
    col.addView(spacer(20f))

    // Backup status
    val lastBackup = AndroidCrypto.lastBackupAt
    val backupCard = card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.label(app, "Backup status"))
        addView(spacer(8f))
        if (lastBackup == 0L) {
            addView(Text.title(app, "No verified backup yet", 16f, Ui.Colors.warning))
            addView(spacer(4f))
            addView(Text.body(app, "Create an encrypted .evorez backup and verify it with Backup Doctor.", 13f))
        } else {
            addView(Text.title(app, "Last backup " + relativeTime(lastBackup), 16f, Ui.Colors.success))
            addView(spacer(4f))
            addView(Text.body(app, "Verified backups are restorable into a separate vault.", 13f))
        }
    })
    col.addView(backupCard)
    col.addView(spacer(20f))

    // Favourites / recent
    val favourites = vault.active().filter { it.favorite }
    if (favourites.isNotEmpty()) {
        col.addView(Text.label(this, "Favourites"))
        col.addView(spacer(8f))
        for (item in favourites.take(5)) col.addView(itemRow(item))
        col.addView(spacer(18f))
    }
    val recent = vault.active().sortedByDescending { it.modifiedAt }.take(6)
    col.addView(Text.label(this, "Recently changed"))
    col.addView(spacer(8f))
    if (recent.isEmpty()) {
        col.addView(Text.body(this, "Nothing here yet. Tap + to add your first login or note.", 13.5f))
    } else {
        for (item in recent) col.addView(itemRow(item))
    }
    col.addView(spacer(24f))
}

fun relativeTime(millis: Long): String {
    val diff = System.currentTimeMillis() - millis
    return when {
        diff < 60_000L -> "just now"
        diff < 3_600_000L -> "${diff / 60_000L} min ago"
        diff < 86_400_000L -> "${diff / 3_600_000L} h ago"
        else -> "${diff / 86_400_000L} d ago"
    }
}

/** A compact list row for any item type. */
fun VaultApp.itemRow(item: VaultItem): View {
    val app = this
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = Ui.glass(app, 16f)
        setPadding(Ui.dp(app, 14f), Ui.dp(app, 12f), Ui.dp(app, 14f), Ui.dp(app, 12f))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) }
        press()
        setOnClickListener { render { showItemEditor(it, item.id) } }
    }
    val badge = TextView(this).apply {
        text = typeGlyph(item.type)
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(Ui.Colors.accent)
        background = Ui.accentPanel(app, 14f, 0x2A)
        layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 38f), Ui.dp(app, 38f))
    }
    row.addView(badge)
    val textCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(app, 12f) }
    }
    textCol.addView(Text.title(this, item.title.ifEmpty { "(untitled)" }, 15f))
    textCol.addView(Text.body(this, subtitleOf(item), 12.5f, Ui.Colors.textTertiary))
    row.addView(textCol)
    if (item.favorite) row.addView(TextView(this).apply { text = "★"; setTextColor(Ui.Colors.accent); textSize = 15f })
    return row
}

fun typeGlyph(type: ItemType): String = when (type) {
    ItemType.LOGIN -> "L"
    ItemType.NOTE -> "N"
    ItemType.TOTP -> "T"
    ItemType.DEV_PROJECT -> "D"
    ItemType.FILE -> "F"
    ItemType.PASSKEY -> "P"
    ItemType.IDENTITY -> "I"
}

fun subtitleOf(item: VaultItem): String = when (item) {
    is LoginItem -> item.username.ifEmpty { item.urls.firstOrNull()?.removePrefix("https://")?.removePrefix("http://") ?: item.email }
    is TotpItem -> item.issuer.ifEmpty { "Authenticator" }
    is NoteItem -> item.kind.wire + " · " + item.content.take(40).replace("\n", " ")
    is `in`.evorez.vault.core.model.DevProjectItem -> item.packageName ?: item.repositoryUrl ?: "developer project"
    is `in`.evorez.vault.core.model.FileItem -> item.attachment?.fileName ?: "file"
    is `in`.evorez.vault.core.model.PasskeyItem -> item.passkey?.relyingParty ?: "passkey"
}.ifEmpty { item.type.wire }

/** Vault tab: filter chips, search, item list. */
fun VaultApp.renderVaultTab(frame: FrameLayout) {
    val app = this
    val scroll = tabContainer(frame)
    val col = scroll.getChildAt(0) as LinearLayout
    val vault = vault ?: return

    col.addView(Text.title(this, "Vault", 26f))
    col.addView(spacer(10f))
    val actionsRow = row()
    val bulkBtn = secondaryButton("Select / bulk") { render { showBulkActions(it) } }
    bulkBtn.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    val authBtn = secondaryButton("Authenticator") { render { showAuthenticator(it) } }
    authBtn.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    actionsRow.addView(bulkBtn)
    actionsRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 8f), 1) })
    actionsRow.addView(authBtn)
    col.addView(actionsRow)
    col.addView(spacer(14f))

    // Filter chips
    val filters = listOf("All", "Logins", "Passkeys", "Authenticator", "Developer", "Files", "Notes")
    val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val chipScroll = android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(chipRow)
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }
    col.addView(chipScroll)
    col.addView(spacer(12f))

    val search = field("Search your vault")
    search.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(s: android.text.Editable?) { /* filtered below on submit */ }
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
    })
    col.addView(search)
    col.addView(spacer(8f))
    col.addView(secondaryButton("Search") {
        vaultQuery = search.text.toString()
        refreshTab()
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(14f))

    fun matchesFilter(item: VaultItem): Boolean = when (vaultFilter) {
        "Logins" -> item is LoginItem
        "Passkeys" -> item is `in`.evorez.vault.core.model.PasskeyItem
        "Authenticator" -> item is TotpItem
        "Developer" -> item is `in`.evorez.vault.core.model.DevProjectItem
        "Files" -> item is `in`.evorez.vault.core.model.FileItem
        "Notes" -> item is NoteItem
        else -> true
    }
    fun matchesQuery(item: VaultItem): Boolean {
        val q = vaultQuery.trim().lowercase()
        if (q.isEmpty()) return true
        val haystack = buildString {
            append(item.title).append(' ').append(item.notes).append(' ').append(item.tags.joinToString(" "))
            when (item) {
                is LoginItem -> append(item.username).append(' ').append(item.email).append(' ').append(item.urls.joinToString(" ")).append(' ').append(item.packageName ?: "")
                is NoteItem -> append(item.content)
                is TotpItem -> append(item.issuer)
                else -> {}
            }
        }.lowercase()
        return haystack.contains(q)
    }

    for (label in filters) {
        val selected = label == vaultFilter
        val chip = TextView(this).apply {
            text = label
            textSize = 12.5f
            setTextColor(if (selected) 0xFF101018.toInt() else Ui.Colors.textSecondary)
            background = if (selected) Ui.accentPill(app, 14f) else Ui.glass(app, 14f)
            setPadding(Ui.dp(app, 14f), Ui.dp(app, 8f), Ui.dp(app, 14f), Ui.dp(app, 8f))
            press()
            setOnClickListener { vaultFilter = label; refreshTab() }
        }
        chipRow.addView(chip)
        chipRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 8f), 1) })
    }

    val items = vault.active().filter { matchesFilter(it) && matchesQuery(it) }
        .sortedWith(compareByDescending<VaultItem> { it.favorite }.thenByDescending { it.modifiedAt })
    if (items.isEmpty()) {
        col.addView(card(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(Text.title(app, "Nothing here", 16f))
            addView(spacer(6f))
            addView(Text.body(app, if (vaultQuery.isNotBlank()) "No items match \"$vaultQuery\"." else "Create a login, note, authenticator entry or developer project with the + button.", 13f))
        }))
    } else {
        col.addView(Text.body(this, "${items.size} item${if (items.size == 1) "" else "s"}", 12.5f, Ui.Colors.textTertiary))
        col.addView(spacer(8f))
        for (item in items) col.addView(itemRow(item))
    }
    col.addView(spacer(24f))
}

var vaultFilter: String = "All"
var vaultQuery: String = ""
