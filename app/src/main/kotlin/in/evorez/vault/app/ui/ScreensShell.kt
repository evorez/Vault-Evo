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
import `in`.evorez.vault.app.ui.design.Icon
import `in`.evorez.vault.app.ui.design.IconView
import `in`.evorez.vault.app.ui.design.Material
import `in`.evorez.vault.app.ui.design.Motion
import `in`.evorez.vault.app.ui.design.NimbusChip
import `in`.evorez.vault.app.ui.Nimbus
import `in`.evorez.vault.app.ui.design.NimbusNav
import `in`.evorez.vault.app.ui.design.NimbusSearch
import `in`.evorez.vault.app.ui.design.OpticalTiers
import `in`.evorez.vault.app.ui.design.SafeArea
import `in`.evorez.vault.app.ui.design.nimbusCard
import `in`.evorez.vault.app.ui.design.nimbusIconButton
import `in`.evorez.vault.app.ui.design.nimbusSecondaryButton
import `in`.evorez.vault.app.ui.design.safeAreaSpacer
import `in`.evorez.vault.core.model.DevProjectItem
import `in`.evorez.vault.core.model.FileItem
import `in`.evorez.vault.core.model.ItemType
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.PasskeyItem
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.VaultItem
import kotlin.math.roundToInt

/**
 * The NIMBUS shell: a content area that fades between tabs, a floating glass
 * navigation bar with the draggable liquid lens, and a contextual creation
 * button.
 *
 * `root` (the FrameLayout handed to a screen) is the shell's permanent frame:
 * child 0 is the whole shell (content + nav + FAB), and each screen appends
 * its own ScrollView as child 1.  Tab switches rebuild the shell in place but
 * leave the persistent nav-anchoring children alone, so the lens can glide
 * from the old tab to the new one instead of blinking.
 */
fun VaultApp.showShell(frame: FrameLayout) {
    val app = this
    markOnShell()
    // The frame is empty here: renderScreen() clears the content layer before
    // calling the screen builder, so nothing of a previous screen can linger.
    clearShellFab()

    val outer = FrameLayout(this).apply {
        layoutParams = FrameLayout.LayoutParams(-1, -1)
    }
    val content = FrameLayout(this).apply {
        layoutParams = FrameLayout.LayoutParams(-1, -1)
    }
    outer.addView(content)

    val tabs = listOf("Home", "Vault", "Notes", "Security", "Settings")
    val icons = listOf(Icon.HOME, Icon.VAULT, Icon.NOTE, Icon.SHIELD, Icon.GEAR)

    val nav = NimbusNav(
        context = this,
        labels = tabs,
        icons = icons,
        initial = tab,
        onTabSelected = { target -> if (target != tab) goHome(target) }
    ).apply {
        clipToPadding = false
        // Floating: 14dp gutters, lifted above the gesture bar.
        layoutParams = FrameLayout.LayoutParams(-1, Ui.dp(app, 72f), Gravity.BOTTOM).apply {
            marginStart = Ui.dp(app, 14f)
            marginEnd = Ui.dp(app, 14f)
            bottomMargin = Ui.dp(app, 12f)
        }
    }
    outer.addView(nav)

    // The creation button.  It is a TextView showing "+" (the exact label the
    // device suite and TalkBack look for) with the NIMBUS accent material
    // painted behind it, and the sheet-open state rotates it 45 degrees.
    val fab = TextView(this).apply {
        text = "+"
        textSize = 30f
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(Ui.Colors.textOnAccent)
        typeface = Ui.typeface(400)
        background = Material.accent(app, Nimbus.R_PILL, glow = true)
        press()
    }
    val fabWrap = FrameLayout(this).apply {
        layoutParams = FrameLayout.LayoutParams(-1, -1)
        isClickable = false
    }
    shellFab = fab
    val fabLp = FrameLayout.LayoutParams(Ui.dp(this, 58f), Ui.dp(this, 58f), Gravity.END or Gravity.BOTTOM).apply {
        marginEnd = Ui.dp(app, 20f)
        // Just above the floating nav bar (72dp tall, 12dp from the bottom).
        bottomMargin = Ui.dp(app, 100f)
    }
    fabWrap.addView(fab, fabLp)
    outer.addView(fabWrap)

    // The content scroller for the selected tab.
    val scroller = ScrollView(this).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        layoutParams = FrameLayout.LayoutParams(-1, -1)
    }
    frame.addView(scroller)
    // The floating shell (nav bar + FAB) is added AFTER the scroller so it is
    // the topmost child: before this the scroller was added on top of it, which
    // painted list rows straight through the translucent nav and sent taps in
    // the nav's band to the list underneath instead of the tabs.
    frame.addView(outer)
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val pad = Ui.dp(app, 20f)
        // Bottom inset: the floating nav occupies the last 84dp (72dp bar +
        // 12dp margin) and the "+" FAB sits from 100dp to 158dp above the
        // bottom edge.  Content must scroll clear of BOTH, or the last row is
        // painted under the glass bar / behind the button.
        setPadding(pad, 0, pad, Ui.dp(app, 176f))
        addView(safeAreaSpacer(12f))
    }
    scroller.addView(col)
    // A flat slot kept for any pre-NIMBUS caller that adds its own content to
    // the frame; an empty view paints nothing.
    frame.addView(FrameLayout(this))

    fun setFab(icon: Icon?, onClick: (() -> Unit)?) {
        if (icon == null || onClick == null) {
            fabWrap.visibility = View.GONE
            return
        }
        fabWrap.visibility = View.VISIBLE
        fab.setOnClickListener { onClick() }
    }

    // Render the active tab's content into `col`.
    when (tab) {
        0 -> {
            setFab(Icon.PLUS) { render { showNewItemPicker(it) } }
            renderHomeInto(col)
        }
        1 -> {
            setFab(Icon.PLUS) { render { showNewItemPicker(it) } }
            renderVaultInto(col)
        }
        2 -> {
            setFab(Icon.PLUS) { render { showNoteEditor(it, null) } }
            renderNotesInto(col)
        }
        3 -> { setFab(null, null); renderSecurityInto(col) }
        else -> { setFab(null, null); renderSettingsInto(col) }
    }

    // Tab-level in-place refresh: rebuild only the content, keep nav + lens.
    tabRenderer = { renderTabInto(col, ::setFab) }

    // A tab switch cross-fades the content rather than hard-cutting it.
    if (!Motion.reduceMotion && OpticalTiers.current != `in`.evorez.vault.app.ui.design.OpticalTier.LITE) {
        col.alpha = 0f
        col.translationY = Ui.dp(this, 8f).toFloat()
        Motion.spring(0f, 1f, config = Motion.Spring.SNAPPY, onUpdate = { p ->
            col.alpha = p.coerceIn(0f, 1f)
            col.translationY = Ui.dp(this, 8f) * (1f - p.coerceIn(0f, 1f))
        })
    }
}

/** Set by the shell so tab-level refreshes don't rebuild the navigation. */
var tabRenderer: () -> Unit = {}

/** The live "+" FAB, so sheets can expand out of it and rotate it while open. */
var shellFab: android.view.View? = null

/**
 * Drops the shell's floating button.  The lock screen (and every other screen
 * pushed over the shell) calls this: while it was only stored in a static, the
 * "+" of the last shell stayed painted above the passphrase field.
 */
fun clearShellFab() {
    shellFab?.let { fab ->
        (fab.parent as? android.view.ViewGroup)?.visibility = android.view.View.GONE
    }
}

/**
 * Motion 46 — while a sheet is open the FAB rotates 45 degrees ("+" becomes a
 * close glyph in place); closing it rotates back.  Purely visual: the label
 * stays exactly "+" for TalkBack and the device suite.
 */
fun rotateFab(open: Boolean) {
    val fab = shellFab ?: return
    val target = if (open) 45f else 0f
    if (Motion.reduceMotion) { fab.rotation = target; return }
    fab.animate().cancel()
    fab.animate().rotation(target).setDuration(if (open) 240L else 200L)
        .setInterpolator(if (open) Motion.easeOutBack else Motion.easeOut).start()
}

/** Pull-to-refresh equivalent: re-render the current tab in place. */
fun VaultApp.refreshTab() {
    val app = this
    val f = tabRenderer
    if (session.state == `in`.evorez.vault.core.session.SessionManager.State.UNLOCKED) f()
}

/** Rebuilds the current tab's content inside the existing shell. */
private fun VaultApp.renderTabInto(col: LinearLayout, setFab: (Icon?, (() -> Unit)?) -> Unit) {
    val app = this
    col.removeAllViews()
    col.addView(safeAreaSpacer(12f))
    when (tab) {
        0 -> { setFab(Icon.PLUS) { render { showNewItemPicker(it) } }; renderHomeInto(col) }
        1 -> { setFab(Icon.PLUS) { render { showNewItemPicker(it) } }; renderVaultInto(col) }
        2 -> { setFab(Icon.PLUS) { render { showNoteEditor(it, null) } }; renderNotesInto(col) }
        3 -> { setFab(null, null); renderSecurityInto(col) }
        else -> { setFab(null, null); renderSettingsInto(col) }
    }
    if (!Motion.reduceMotion) {
        col.alpha = 0f
        Motion.spring(0f, 1f, config = Motion.Spring.SNAPPY, onUpdate = { col.alpha = it.coerceIn(0f, 1f) })
    }
}

/**
 * Kept for source compatibility with the pre-NIMBUS screens: returns a fresh
 * scroller column inside [frame].  New code uses the [renderXInto] helpers.
 */
fun VaultApp.tabContainer(frame: FrameLayout): ScrollView {
    val app = this
    while (frame.childCount > 1) frame.removeViewAt(frame.childCount - 1)
    return ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
        addView(column())
        layoutParams = FrameLayout.LayoutParams(-1, -1)
        frame.addView(this)
    }
}

// ---------------------------------------------------------------------- home

/** Home: greeting, vault hero, quick actions, backup state, favourites. */
fun VaultApp.renderHomeTab(frame: FrameLayout) {
    val col = tabContainer(frame).getChildAt(0) as LinearLayout
    col.addView(safeAreaSpacer(12f))
    renderHomeInto(col)
}

fun VaultApp.renderHomeInto(col: LinearLayout) {
    val app = this
    val vault = vault ?: return
    val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
    val greeting = when {
        hour < 5 -> "Good night"
        hour < 12 -> "Good morning"
        hour < 18 -> "Good afternoon"
        else -> "Good evening"
    }
    col.addView(Text.label(this, "EVOREZ VAULT"))
    col.addView(spacer(4f))
    col.addView(Text.display(this, greeting, 30f))
    col.addView(spacer(4f))
    col.addView(Text.body(this, vault.name, 15f, Ui.Colors.textSecondary))
    col.addView(spacer(16f))

    // Hero: the vault at a glance — item count, lock policy, quick lock.
    val lastBackup = AndroidCrypto.lastBackupAt
    val health = `in`.evorez.vault.core.audit.PasswordHealth.analyse(vault)
    val hero = nimbusCard(this, `in`.evorez.vault.app.ui.Nimbus.R_PANEL, elevated = true, padH = 18f, padV = 16f) { card ->
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        left.addView(Text.label(this, "Vault status"))
        left.addView(spacer(6f))
        left.addView(Text.title(this, "${vault.active().size} items protected", 18f))
        left.addView(spacer(3f))
        left.addView(Text.body(this,
            if (session.lockOnBackground) "Locks the moment you leave" else "Stays unlocked while you work",
            12.5f, Ui.Colors.textTertiary))
        top.addView(left)
        val lockBtn = nimbusIconButton(this, Icon.LOCK, tint = Ui.Colors.accent, sizeDp = 46f) { lock() }
        top.addView(lockBtn)
        card.addView(top)
        card.addView(spacer(14f))
        // Two compact status pills: password health + backup freshness.
        val pills = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun pill(icon: Icon, text: String, tint: Int) {
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Material.glass(app, 999f)
                setPadding(Ui.dp(app, 11f), Ui.dp(app, 7f), Ui.dp(app, 13f), Ui.dp(app, 7f))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = Ui.dp(app, 8f) }
            }
            chip.addView(IconView(this).apply {
                this.icon = icon; this.tint = tint; weightDp = 2f
            }, LinearLayout.LayoutParams(Ui.dp(app, 15f), Ui.dp(app, 15f)))
            chip.addView(spacer(6f).let { v ->
                v.layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 6f), 1)
                v
            })
            chip.addView(Text.title(this, text, 12.5f, Ui.Colors.textSecondary).apply { typeface = Ui.typeface(560) })
            pills.addView(chip)
        }
        val healthTint = when (health.severity) {
            `in`.evorez.vault.core.audit.PasswordHealth.Severity.OK -> Ui.Colors.success
            `in`.evorez.vault.core.audit.PasswordHealth.Severity.LOW -> Ui.Colors.accent
            `in`.evorez.vault.core.audit.PasswordHealth.Severity.MEDIUM -> Ui.Colors.warning
            else -> Ui.Colors.danger
        }
        pill(Icon.SHIELD, "Health ${health.score}", healthTint)
        pill(
            Icon.BACKUP,
            if (lastBackup == 0L) "No backup yet" else "Backed up " + relativeTime(lastBackup),
            if (lastBackup == 0L) Ui.Colors.warning else Ui.Colors.success
        )
        card.addView(pills)
    }
    col.addView(hero)
    col.addView(spacer(14f))

    // Quick actions: lock, backup, authenticator, generator.
    val quick = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    fun quickAction(icon: Icon, label: String, onClick: () -> Unit) {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Material.glass(app, `in`.evorez.vault.app.ui.Nimbus.R_CONTROL)
            setPadding(0, Ui.dp(app, 12f), 0, Ui.dp(app, 11f))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (quick.childCount > 0) marginStart = Ui.dp(app, 8f)
            }
            press()
            setOnClickListener { onClick() }
        }
        tile.addView(IconView(this).apply {
            this.icon = icon; tint = Ui.Colors.accent; weightDp = 2f
        }, LinearLayout.LayoutParams(Ui.dp(app, 20f), Ui.dp(app, 20f)))
        tile.addView(spacer(7f).let { v -> v.layoutParams = LinearLayout.LayoutParams(1, Ui.dp(app, 6f)); v })
        tile.addView(Text.title(this, label, 11f, Ui.Colors.textSecondary).apply {
            typeface = Ui.typeface(560); gravity = Gravity.CENTER; maxLines = 1
            // Four tiles across a narrow phone: let the label shrink rather
            // than clip ("Authenticator" must stay legible and exact).
            if (android.os.Build.VERSION.SDK_INT >= 27) {
                setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }
        })
        quick.addView(tile)
    }
    quickAction(Icon.LOCK, "Lock") { lock() }
    quickAction(Icon.BACKUP, "Backup") { backupNow() }
    quickAction(Icon.AUTHENTICATOR, "Authenticator") { render { showAuthenticator(it) } }
    quickAction(Icon.GENERATOR, "Generate") { showGeneratorSheet() }
    col.addView(quick)
    col.addView(spacer(18f))

    // Backup status card.
    val backupCard = nimbusCard(this, `in`.evorez.vault.app.ui.Nimbus.R_CARD) { card ->
        card.addView(Text.label(this, "Backup status"))
        card.addView(spacer(8f))
        if (lastBackup == 0L) {
            card.addView(Text.title(this, "No verified backup yet", 16f, Ui.Colors.warning))
            card.addView(spacer(4f))
            card.addView(Text.body(this, "Create an encrypted .evorez backup and verify it with Backup Doctor.", 13f))
        } else {
            card.addView(Text.title(this, "Last backup " + relativeTime(lastBackup), 16f, Ui.Colors.success))
            card.addView(spacer(4f))
            card.addView(Text.body(this, "Verified backups are restorable into a separate vault.", 13f))
        }
        card.addView(spacer(12f))
        card.addView(nimbusSecondaryButton(this, if (lastBackup == 0L) "Create a verified backup" else "Back up again", compact = true) {
            backupNow()
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    }
    col.addView(backupCard)
    col.addView(spacer(18f))

    // Favourites / recent
    val favourites = vault.active().filter { it.favorite }
    if (favourites.isNotEmpty()) {
        col.addView(Text.label(this, "Favourites"))
        col.addView(spacer(8f))
        val favRows = favourites.take(5).map { itemRow(it) }
        favRows.forEach { col.addView(it) }
        staggerRows(favRows)
        col.addView(spacer(14f))
    }
    val recent = vault.active().sortedByDescending { it.modifiedAt }.take(6)
    col.addView(Text.label(this, "Recently changed"))
    col.addView(spacer(8f))
    if (recent.isEmpty()) {
        col.addView(nimbusCard(this, `in`.evorez.vault.app.ui.Nimbus.R_CARD) { card ->
            card.addView(Text.title(this, "Nothing here yet", 15f))
            card.addView(spacer(4f))
            card.addView(Text.body(this, "Tap + to add your first login or note.", 13f))
        })
    } else {
        val recentRows = recent.map { itemRow(it) }
        recentRows.forEach { col.addView(it) }
        staggerRows(recentRows)
    }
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

/** A NIMBUS list row: an accent type plate, title + subtitle, trailing chevron. */
fun VaultApp.itemRow(item: VaultItem): View {
    val app = this
    val row = `in`.evorez.vault.app.ui.design.NimbusCard(this, `in`.evorez.vault.app.ui.Nimbus.R_CONTROL).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(app, 12f), Ui.dp(app, 10f), Ui.dp(app, 12f), Ui.dp(app, 10f))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) }
        press()
        setOnClickListener { render { showItemEditor(it, item.id) } }
        // Long-press: a NIMBUS context menu for the common row actions.
        setOnLongClickListener {
            `in`.evorez.vault.app.ui.design.PressFeedback.pulse(this)
            app.showContextMenu(
                item.title.ifEmpty { "(untitled)" },
                listOf(
                    "Edit" to { render { showItemEditor(it, item.id) } },
                    (if (item.favorite) "Remove from favourites" else "Add to favourites") to {
                        edit { v -> v.copy(items = v.items.map { if (it.id == item.id) toggleFavorite(it) else it }) }
                        // Motion 27 — the favourite star pops when the flag flips:
                        // a spring scale on the row that was just toggled.
                        `in`.evorez.vault.app.ui.design.PressFeedback.pulse(this)
                        Motion.tick(this)
                        refreshTab()
                    },
                    "Move to trash" to {
                        edit { v -> `in`.evorez.vault.core.ops.VaultOps.setTrashed(v, setOf(item.id), true) }
                        refreshTab()
                    }
                ),
                destructive = setOf("Move to trash")
            )
            true
        }
    }
    val plate = FrameLayout(this).apply {
        background = Material.plate(app, Ui.Colors.accentMuted, 40f, 13f)
        layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 40f), Ui.dp(app, 40f))
    }
    plate.addView(IconView(this).apply {
        icon = iconForType(item.type)
        tint = Ui.Colors.accent
        weightDp = 2f
    }, FrameLayout.LayoutParams(Ui.dp(app, 19f), Ui.dp(app, 19f), Gravity.CENTER))
    row.addView(plate)
    val textCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(app, 12f) }
    }
    textCol.addView(Text.title(this, item.title.ifEmpty { "(untitled)" }, 15f).apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    })
    textCol.addView(spacer(2f).let { v -> v.layoutParams = LinearLayout.LayoutParams(1, Ui.dp(app, 3f)); v })
    textCol.addView(Text.body(this, subtitleOf(item), 12.5f, Ui.Colors.textTertiary).apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    })
    row.addView(textCol)
    if (item.favorite) {
        row.addView(IconView(this).apply {
            icon = Icon.STAR_FILLED; tint = Ui.Colors.accent; weightDp = 2f
        }, LinearLayout.LayoutParams(Ui.dp(app, 16f), Ui.dp(app, 16f)))
        row.addView(spacer(6f).let { v -> v.layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 6f), 1); v })
    }
    row.addView(IconView(this).apply {
        icon = Icon.CHEVRON_RIGHT; tint = Ui.Colors.textTertiary; weightDp = 1.8f
    }, LinearLayout.LayoutParams(Ui.dp(app, 15f), Ui.dp(app, 15f)))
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

/** Vector icon for an item type, used on plates, rows and headers. */
fun iconForType(type: ItemType): Icon = when (type) {
    ItemType.LOGIN -> Icon.KEY
    ItemType.NOTE -> Icon.NOTE
    ItemType.TOTP -> Icon.AUTHENTICATOR
    ItemType.DEV_PROJECT -> Icon.TERMINAL
    ItemType.FILE -> Icon.FILE
    ItemType.PASSKEY -> Icon.SHIELD
    ItemType.IDENTITY -> Icon.USER
}

fun subtitleOf(item: VaultItem): String = when (item) {
    is LoginItem -> item.username.ifEmpty { item.urls.firstOrNull()?.removePrefix("https://")?.removePrefix("http://") ?: item.email }
    is TotpItem -> item.issuer.ifEmpty { "Authenticator" }
    is NoteItem -> item.kind.wire + " · " + item.content.take(40).replace("\n", " ")
    is DevProjectItem -> item.packageName ?: item.repositoryUrl ?: "developer project"
    is FileItem -> item.attachment?.fileName ?: "file"
    is PasskeyItem -> item.passkey?.relyingParty ?: "passkey"
}.ifEmpty { item.type.wire }

// --------------------------------------------------------------------- vault

/** Vault tab: filter chips, search, item list. */
fun VaultApp.renderVaultTab(frame: FrameLayout) {
    val col = tabContainer(frame).getChildAt(0) as LinearLayout
    col.addView(safeAreaSpacer(12f))
    renderVaultInto(col)
}

var vaultFilter: String = "All"
var vaultQuery: String = ""

fun VaultApp.renderVaultInto(col: LinearLayout) {
    val app = this
    val vault = vault ?: return

    // Header
    col.addView(Text.display(this, "Vault", 30f))
    col.addView(spacer(4f))
    col.addView(Text.body(this, "${vault.active().size} items · encrypted locally", 13f, Ui.Colors.textTertiary))
    col.addView(spacer(14f))

    // Search capsule (live query on text change; the button below keeps the
    // explicit-submit path too).
    val search = NimbusSearch(this, "Search your vault") { q ->
        if (q != vaultQuery) { vaultQuery = q }
    }
    search.field.setText(vaultQuery)
    col.addView(search, LinearLayout.LayoutParams(-1, -2))
    col.addView(spacer(10f))

    // Filter chips
    val filters = listOf("All", "Logins", "Passkeys", "Authenticator", "Developer", "Files", "Notes")
    val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val chipScroll = android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(chipRow)
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }
    for (label in filters) {
        val chip = NimbusChip(this, label, label == vaultFilter)
        chip.setOnClickListener { vaultFilter = label; refreshTab() }
        chipRow.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = Ui.dp(app, 8f) })
    }
    col.addView(chipScroll)
    col.addView(spacer(10f))

    // Quick actions row
    val actionsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    actionsRow.addView(nimbusSecondaryButton(this, "Select / bulk", compact = true) { render { showBulkActions(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    actionsRow.addView(spacer(8f).let { v -> v.layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 8f), 1); v })
    actionsRow.addView(nimbusSecondaryButton(this, "Authenticator", compact = true) { render { showAuthenticator(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    col.addView(actionsRow)
    col.addView(spacer(14f))

    fun matchesFilter(item: VaultItem): Boolean = when (vaultFilter) {
        "Logins" -> item is LoginItem
        "Passkeys" -> item is PasskeyItem
        "Authenticator" -> item is TotpItem
        "Developer" -> item is DevProjectItem
        "Files" -> item is FileItem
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

    val items = vault.active().filter { matchesFilter(it) && matchesQuery(it) }
        .sortedWith(compareByDescending<VaultItem> { it.favorite }.thenByDescending { it.modifiedAt })
    if (items.isEmpty()) {
        col.addView(nimbusCard(this, `in`.evorez.vault.app.ui.Nimbus.R_CARD) { card ->
            card.addView(Text.title(this, "Nothing here", 16f))
            card.addView(spacer(6f))
            card.addView(Text.body(this,
                if (vaultQuery.isNotBlank()) "No items match \"$vaultQuery\"." else "Create a login, note, authenticator entry or developer project with the + button.",
                13f))
        })
    } else {
        col.addView(Text.label(this, "${items.size} item${if (items.size == 1) "" else "s"}"))
        col.addView(spacer(8f))
        // Rows enter with a short stagger, capped so a long list never feels slow.
        val rows = items.map { itemRow(it) }
        rows.forEach { col.addView(it) }
        staggerRows(rows)
    }
}

/**
 * Motion 24 — list rows enter with a staggered rise, capped at the first 8 rows
 * so a long list never feels slow.  Each row is shifted down 10dp and faded in
 * with a 28ms cascade; honouring reduce-motion skips the whole cascade.
 */
fun staggerRows(rows: List<View>, baseDelay: Long = 24L, maxStaggered: Int = 8) {
    if (Motion.reduceMotion) return
    val shift = rows.firstOrNull()?.let { Ui.dp(it.context, 10f).toFloat() } ?: 0f
    rows.forEachIndexed { index, row ->
        if (index >= maxStaggered) return@forEachIndexed
        row.alpha = 0f
        row.translationY = shift
        row.postDelayed({
            if (row.isAttachedToWindow) {
                Motion.spring(0f, 1f, config = Motion.Spring.SNAPPY, onUpdate = { p ->
                    val f = p.coerceIn(0f, 1f)
                    row.alpha = f
                    row.translationY = shift * (1f - f)
                })
            } else {
                row.alpha = 1f
                row.translationY = 0f
            }
        }, baseDelay * index)
    }
}
