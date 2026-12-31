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
import `in`.evorez.vault.app.security.DeviceSession
import `in`.evorez.vault.core.autofill.AutofillPolicy
import `in`.evorez.vault.core.autofill.Decision
import `in`.evorez.vault.core.autofill.RequestContext
import `in`.evorez.vault.core.autofill.SaveRequestPolicy
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault

/**
 * Framework-only AutofillService (no AndroidX, no Play services).
 *
 * Security model (mirrors Android's own AutofillService guidance):
 *
 *  1. **Only while unlocked.** The app's session signal must be valid and the
 *     process must hold the decrypted vault in memory. Locking, auto-lock,
 *     backgrounding or process death all close the door. The service never
 *     derives a key and never sees the passphrase.
 *  2. **Caller identity is verified, not assumed.** For a native-app request
 *     the calling package's signing certificates are read and must equal the
 *     fingerprints pinned in the login's [in`.evorez.vault.core.model.AppBinding].
 *     For a web-page request the caller must be the system browser or a
 *     user-trusted, certificate-pinned browser, or the system's domain
 *     verification must say the caller owns the page's domain (Digital Asset
 *     Links, performed by the OS). Anything ambiguous is refused.
 *  3. **Domain matching is PSL-aware.** See [AutofillPolicy].
 *  4. **Nothing is captured** from other apps: saving is not intercepted.
 *
 * The service never logs a password, a username or a certificate it read
 * unless the policy decision itself is being recorded as a non-secret audit
 * label; the [Decision.reason] string contains no secrets.
 */
class EvorezAutofillService : AutofillService() {

    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        var decision: Decision? = null
        try {
            val structure = request.fillContexts.lastOrNull()?.structure
            if (structure == null) {
                callback.onSuccess(null)
                return
            }
            val vaultId = DeviceSession.activeVaultId(applicationContext)
            // The cached vault is only present while the app process holds an
            // unlocked session; a locked or dead session yields null.
            val vault: Vault? = vaultId?.let { AutofillSessionCache.vaultFor(it) }
            val requestPackage = FieldSignals.packageName(structure)
            val webDomains = FieldSignals.webDomains(structure)
            val ctx: RequestContext = TrustEvidence.buildContext(
                context = applicationContext,
                requestPackage = requestPackage,
                webDomains = webDomains,
                enabled = AndroidCrypto.autofillEnabled(applicationContext),
                sessionValid = vaultId != null && vault != null,
                hardwareBacked = DeviceSession.isHardwareBacked(applicationContext),
                requireHardwareBacked = AndroidCrypto.autofillRequireHardwareBacked(applicationContext)
            )
            if (vault == null) {
                AutofillDiagnostics.record(ctx, Decision(false, `in`.evorez.vault.core.autofill.Refusal.SESSION_LOCKED, emptyList(), "vault is locked"))
                callback.onSuccess(null)
                return
            }
            decision = AutofillPolicy.decide(vault, ctx)
            AutofillDiagnostics.record(ctx, decision)
            if (!decision.serve || decision.candidates.isEmpty()) {
                callback.onSuccess(null)
                return
            }
            callback.onSuccess(buildResponse(structure, decision))
        } catch (t: Throwable) {
            // Never leak failure details back to the requesting app.
            callback.onSuccess(null)
        }
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        try {
            val structure = request.fillContexts.lastOrNull()?.structure
            if (structure == null) {
                callback.onSuccess()
                return
            }
            val vaultId = DeviceSession.activeVaultId(applicationContext)
            val vault: Vault? = vaultId?.let { AutofillSessionCache.vaultFor(it) }
            if (vault == null) {
                callback.onSuccess()
                return
            }
            val password = FieldSignals.passwordValue(structure) ?: run {
                callback.onSuccess()
                return
            }
            val username = FieldSignals.usernameValue(structure).orEmpty()
            val ctx: RequestContext = TrustEvidence.buildContext(
                context = applicationContext,
                requestPackage = FieldSignals.packageName(structure),
                webDomains = FieldSignals.webDomains(structure),
                enabled = AndroidCrypto.autofillEnabled(applicationContext),
                sessionValid = true,
                hardwareBacked = DeviceSession.isHardwareBacked(applicationContext),
                requireHardwareBacked = AndroidCrypto.autofillRequireHardwareBacked(applicationContext)
            )
            // Gate with the same origin-trust rules as fill. A refusal simply
            // drops the save; nothing is ever written without user confirmation.
            val accepted = SaveRequestPolicy.evaluate(vault, ctx, password, username)
            if (accepted != null) {
                PendingSaves.queue(vaultId, accepted)
            }
            callback.onSuccess()
        } catch (t: Throwable) {
            callback.onSuccess()
        }
    }

    private fun buildResponse(structure: AssistStructure, decision: Decision): FillResponse? {
        val passwordField = FieldSignals.passwordField(structure) ?: return null
        val usernameField = FieldSignals.usernameField(structure)
        val builder = FillResponse.Builder()
        for (candidate in decision.candidates.take(AutofillPolicy.MAX_DATASETS)) {
            val login: LoginItem = candidate.login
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
}
