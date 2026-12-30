package `in`.evorez.vault.app.autofill

import android.app.assist.AssistStructure
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.core.autofill.AutofillPolicy
import `in`.evorez.vault.app.security.DeviceSession
import `in`.evorez.vault.core.model.LoginItem

/**
 * Framework-only AutofillService (no AndroidX, no Play services).
 *
 * The brief asks for autofill and for protection against leaks. The rules
 * implemented here follow from that:
 *
 *  - Datasets are only offered while the app's own session signal says the
 *    vault is unlocked and the app process holds the decrypted vault in
 *    memory ([AutofillSessionCache]). Locking, auto-lock or backgrounding the
 *    app clears both, so a background fill request cannot open the vault on its
 *    own. The service never derives a key and never sees the passphrase.
 *  - Only non-trashed, non-archived logins with a password are candidates, and
 *    only when they match the requesting app's package name or the web page's
 *    domain. No match means no response at all.
 *  - Passwords go straight into [AutofillValue] datasets for the system to
 *    deliver to the target field. They are never logged, written or sent.
 *  - Saving credentials from other apps is deliberately not implemented; the
 *    app's own editor is the only write path.
 */
class EvorezAutofillService : AutofillService() {

    override fun onFillRequest(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback
    ) {
        try {
            val structure = request.fillContexts.lastOrNull()?.structure
            if (structure == null) {
                callback.onSuccess(null)
                return
            }
            val vaultId = DeviceSession.activeVaultId(applicationContext)
            val allowed = AutofillPolicy.canServe(
                autofillEnabledByUser = AndroidCrypto.autofillEnabled(applicationContext),
                sessionValid = vaultId != null,
                hardwareBacked = DeviceSession.isHardwareBacked(applicationContext),
                requireHardwareBacked = false
            )
            if (!allowed || vaultId == null) {
                callback.onSuccess(null)
                return
            }
            // Only the live, already-decrypted vault from this app process.
            val vault = AutofillSessionCache.vaultFor(vaultId)
            if (vault == null) {
                callback.onSuccess(null)
                return
            }
            callback.onSuccess(buildResponse(structure, vault))
        } catch (t: Throwable) {
            // Never leak failure details back to the requesting app.
            callback.onSuccess(null)
        }
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        // Deliberately not implemented: credentials are written only from the
        // app's own editor, never captured from other applications.
        callback.onSuccess()
    }

    // ------------------------------------------------------------------ logic

    private fun buildResponse(
        structure: AssistStructure,
        vault: `in`.evorez.vault.core.model.Vault
    ): FillResponse? {
        val passwordField = FieldSignals.passwordField(structure) ?: return null
        val usernameField = FieldSignals.usernameField(structure)
        val domain = FieldSignals.webDomain(structure)
        val pkg = FieldSignals.packageName(structure)
        val candidates = vault.items.filterIsInstance<LoginItem>()
            .filter { !it.trashed && !it.archived && it.password.isNotEmpty() }
            .filter { AutofillPolicy.matchesOrigin(it.urls, it.packageName, it.title, domain, pkg) }
            .take(MAX_DATASETS)
        if (candidates.isEmpty()) return null

        val builder = FillResponse.Builder()
        for (login in candidates) {
            // Framework list layout: no app resource ids needed at all.
            val views = RemoteViews(packageName, android.R.layout.simple_list_item_2)
            views.setTextViewText(android.R.id.text1, login.title.ifEmpty { "(untitled login)" })
            views.setTextViewText(android.R.id.text2, login.username.ifEmpty { login.email })
            val dataset = Dataset.Builder(views)
            if (usernameField != null) {
                dataset.setValue(usernameField.id, AutofillValue.forText(login.username.ifEmpty { login.email }), views)
            }
            dataset.setValue(passwordField.id, AutofillValue.forText(login.password), views)
            builder.addDataset(dataset.build())
        }
        return builder.build()
    }

    companion object {
        const val MAX_DATASETS = 8
    }
}
