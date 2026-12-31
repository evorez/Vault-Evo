package `in`.evorez.vault.app.ui

import android.widget.FrameLayout
import android.widget.LinearLayout
import `in`.evorez.vault.app.autofill.PendingSaves
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.autofill.PasswordAutosave

/**
 * Password autosave confirmation (Phase 3C).
 *
 * A save observed by the AutofillService is only ever a *proposal*. This screen
 * shows exactly what would be saved, where it would go, warns about duplicates
 * and reused passwords, and writes only when the user explicitly confirms.
 */

/** Holds the proposal currently awaiting confirmation, if any. */
private var pendingProposal: PasswordAutosave.Proposal? = null
private var pendingMessage: String? = null

/**
 * Called when the app returns to the foreground. If an origin-verified save was
 * queued by the AutofillService, build a proposal and show it for confirmation.
 * Returns true when a confirmation screen was shown.
 */
fun VaultApp.showPendingAutosaveIfAny(frame: FrameLayout): Boolean {
    val v = vault ?: return false
    // Only interrupt the main shell: never clobber an editor or auth screen the
    // user is actively on. A queued save simply waits for the next resume.
    if (!isOnShell()) return false
    val queued = PendingSaves.peek() ?: return false
    val (vaultId, accepted) = queued
    val obs = PasswordAutosave.Observation(
        password = accepted.password,
        username = accepted.username,
        url = accepted.url,
        packageName = accepted.packageName,
        titleHint = accepted.titleHint
    )
    val proposal = PasswordAutosave.propose(
        vaults = listOf(v),
        obs = obs,
        preferredVaultId = vaultId ?: v.id
    )
    PendingSaves.take() // consume the entry now that it has been evaluated
    if (proposal == null) {
        // Nothing to change (same password already stored, or empty).
        return false
    }
    pendingProposal = proposal
    pendingMessage = null
    render { showAutosaveConfirm(it) }
    return true
}

/** Clears any pending autosave state (called on session lock). */
fun clearPendingAutosave() {
    pendingProposal = null
    pendingMessage = null
    PendingSaves.clear()
}

fun VaultApp.showAutosaveConfirm(frame: FrameLayout) {
    val proposal = pendingProposal
    val v = vault
    if (proposal == null || v == null) {
        render { showShell(it) }
        return
    }
    pendingMessage = null

    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(Ui.Colors.background)
    }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)

    col.addView(Text.label(this, "Save password"))
    col.addView(spacer(8f))
    col.addView(Text.title(this, proposal.title.ifEmpty { "Untitled login" }, 20f))
    col.addView(spacer(4f))
    col.addView(Text.body(this, proposal.message, 13f, Ui.Colors.textSecondary))

    col.addView(spacer(12f))
    col.addView(Text.body(
        this,
        if (proposal.action == PasswordAutosave.Action.UPDATE)
            "This password replaces the one currently saved for ${proposal.updated.username.ifEmpty { proposal.title }}."
        else
            "A new login will be added for ${proposal.updated.username.ifEmpty { proposal.title }}.",
        12.5f, Ui.Colors.textTertiary
    ))

    if (proposal.historyEntryAdded) {
        col.addView(spacer(8f))
        col.addView(Text.body(this, "The previous password will be kept in encrypted history.", 12.5f, Ui.Colors.textTertiary))
    }
    if (proposal.duplicates.isNotEmpty()) {
        col.addView(spacer(8f))
        col.addView(Text.body(
            this,
            "Already used by: " + proposal.duplicates.joinToString(", ") { it.title.ifEmpty { "Untitled" } },
            12.5f, Ui.Colors.warning
        ))
    }
    if (proposal.reusedPasswordElsewhere.isNotEmpty()) {
        col.addView(spacer(8f))
        col.addView(Text.body(
            this,
            "Same password used in: " + proposal.reusedPasswordElsewhere.joinToString(", ") { it.title.ifEmpty { "Untitled" } },
            12.5f, Ui.Colors.warning
        ))
    }

    col.addView(spacer(14f))
    col.addView(Text.body(this, "Destination vault: ${proposal.destination.name}", 12.5f, Ui.Colors.textSecondary))
    if (proposal.destinationOptions.size > 1) {
        col.addView(spacer(10f))
        for (opt in proposal.destinationOptions) {
            val label = (if (opt.selected) "\u2713 " else "") + opt.name
            col.addView(secondaryButton(label) {
                val moved = PasswordAutosave.moveTo(proposal, listOf(v), opt.vaultId)
                if (moved != null) {
                    pendingProposal = moved
                }
                render { showAutosaveConfirm(it) }
            }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
            col.addView(spacer(6f))
        }
    }

    col.addView(spacer(16f))
    col.addView(primaryButton(if (proposal.action == PasswordAutosave.Action.UPDATE) "Update saved password" else "Save to vault") {
        val current = pendingProposal ?: return@primaryButton
        // Write only the single confirmed item, so anything else edited in the
        // vault since the proposal was built is preserved.
        upsert(current.updated)
        val saved = vault?.items?.any { it.id == current.updated.id } ?: false
        if (saved) {
            record(
                if (current.action == PasswordAutosave.Action.UPDATE) AuditLog.Event.ITEM_UPDATED else AuditLog.Event.ITEM_CREATED,
                current.title,
                detail = "autosave"
            )
            toast("Password saved")
            clearPendingAutosave()
            render { showShell(it) }
        } else {
            toast("Could not save — check storage")
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Not now") {
        clearPendingAutosave()
        render { showShell(it) }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}
