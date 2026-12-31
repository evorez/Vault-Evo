package `in`.evorez.vault.app.credentials

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.provider.BeginCreateCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPasswordOption
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.CreateEntry
import androidx.credentials.provider.CredentialProviderService
import androidx.credentials.provider.PasswordCredentialEntry
import androidx.credentials.provider.PendingIntentHandler
import androidx.credentials.provider.ProviderClearCredentialStateRequest
import androidx.credentials.provider.PublicKeyCredentialEntry
import `in`.evorez.vault.core.webauthn.CredentialProviderPolicy
import `in`.evorez.vault.core.webauthn.WebAuthnMessages

/**
 * The genuine Android Credential Manager provider (Phase 3B).
 *
 * Compiled only in the Gradle/CI build, where the official
 * `androidx.credentials:credentials` artifact is available from Google Maven.
 *
 * It implements the documented query phase:
 *  - Only answers while the vault is unlocked in the app process. When locked
 *    it offers a single "Unlock Evorez Vault" authentication action that opens
 *    the app; the app then re-runs the query once unlocked.
 *  - For a `BeginGetPublicKeyCredentialOption` it offers one
 *    [PublicKeyCredentialEntry] per matching passkey, gated on the origin the
 *    credential manager reports for the calling app.
 *  - For a `BeginGetPasswordOption` it offers one [PasswordCredentialEntry]
 *    per matching login.
 *  - For a `BeginCreatePublicKeyCredentialOption` / password create request it
 *    offers a [CreateEntry] that launches the app's creation activity, so the
 *    user confirms before a credential is written.
 *
 * The final phase (returning the assertion or the new passkey) runs in
 * [CredentialResultActivity], launched by the entry's PendingIntent.
 */
class EvorezCredentialProviderService : CredentialProviderService() {

    override fun onBeginGetCredentialRequest(
        request: BeginGetCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>
    ) {
        try {
            val unlocked = CredentialProviderSupport.unlockedVault(this)
            if (unlocked == null) {
                callback.onResult(lockedResponse())
                return
            }
            val (_, vault) = unlocked
            val builder = BeginGetCredentialResponse.Builder()
            var added = 0

            for (option in request.beginGetCredentialOptions) {
                when (option) {
                    is BeginGetPublicKeyCredentialOption -> {
                        val origin = originOf(request.callingAppInfo, option.candidateQueryData)
                        val parsed = WebAuthnMessages.parseRequestOptions(option.requestJson, origin)
                        val rp = parsed?.rpId ?: continue
                        val entries = CredentialProviderPolicy.passkeyEntries(vault, rp, origin)
                        for (entry in entries) {
                            val item = CredentialProviderPolicy.passkeyFor(vault, entry.itemId) ?: continue
                            val intent = CredentialResultActivity.intentForGet(
                                this, item.id, rp, option.requestJson, origin, option.id
                            )
                            val pi = PendingIntent.getActivity(
                                this, item.id.hashCode(), intent,
                                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                            )
                            val credentialEntry = PublicKeyCredentialEntry.Builder(
                                this,
                                item.passkey?.userName?.ifBlank { item.title } ?: item.title,
                                pi,
                                option
                            ).setDisplayName(item.passkey?.userDisplayName ?: item.title)
                                .build()
                            builder.addCredentialEntry(credentialEntry)
                            added++
                        }
                    }
                    is BeginGetPasswordOption -> {
                        // Password requests do not carry a JSON RP; the origin
                        // (when the caller is a privileged browser) or the
                        // calling package identify the site.
                        val origin = originOf(request.callingAppInfo, option.candidateQueryData)
                        val rp = CredentialProviderPolicy.rpFor(origin) ?: continue
                        val entries = CredentialProviderPolicy.passwordEntries(vault, rp, origin)
                        for (entry in entries) {
                            val login = CredentialProviderPolicy.loginFor(vault, entry.itemId) ?: continue
                            val intent = CredentialResultActivity.intentForPasswordGet(this, login.id, rp, origin, option.id)
                            val pi = PendingIntent.getActivity(
                                this, login.id.hashCode(), intent,
                                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                            )
                            val credentialEntry = PasswordCredentialEntry.Builder(
                                this,
                                login.username.ifEmpty { login.email }.ifEmpty { login.title },
                                pi,
                                option
                            ).setDisplayName(login.title).build()
                            builder.addCredentialEntry(credentialEntry)
                            added++
                        }
                    }
                }
            }
            if (added == 0) {
                // Nothing matched: return an empty response (the system treats
                // this as "provider had no credentials", not an error).
                callback.onResult(BeginGetCredentialResponse.Builder().build())
            } else {
                callback.onResult(builder.build())
            }
        } catch (t: Throwable) {
            callback.onResult(lockedResponse())
        }
    }

    override fun onBeginCreateCredentialRequest(
        request: BeginCreateCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>
    ) {
        try {
            val unlocked = CredentialProviderSupport.unlockedVault(this)
            if (unlocked == null) {
                callback.onResult(BeginCreateCredentialResponse.Builder().build())
                return
            }
            val (_, vault) = unlocked
            val origin = originOf(request.callingAppInfo, request.candidateQueryData)
            val builder = BeginCreateCredentialResponse.Builder()
            var added = 0

            val requestJson = (request as? androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest)?.requestJson
            if (requestJson != null) {
                val options = WebAuthnMessages.parseCreationOptions(requestJson, origin) ?: run {
                    callback.onResult(builder.build())
                    return
                }
                if (!CredentialProviderPolicy.canCreatePasskey(options.rpId, origin)) {
                    callback.onResult(builder.build())
                    return
                }
                val intent = CredentialResultActivity.intentForCreatePasskey(
                    this, options.rpId, requestJson, origin, request.type
                )
                val pi = PendingIntent.getActivity(
                    this, options.rpId.hashCode(), intent,
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val account = options.userName.ifBlank { options.rpId }
                builder.addCreateEntry(
                    CreateEntry.Builder(account, pi)
                        .setDescription("Save a passkey for ${options.rpId}")
                        .build()
                )
                added++
            } else {
                // Password creation: ask the user in-app before writing.
                val intent = CredentialResultActivity.intentForCreatePassword(this, request.type)
                val pi = PendingIntent.getActivity(
                    this, 4711, intent,
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addCreateEntry(
                    CreateEntry.Builder(vault.name.ifBlank { "Evorez Vault" }, pi)
                        .setDescription("Save this password to Evorez Vault")
                        .build()
                )
                added++
            }
            if (added == 0) callback.onResult(BeginCreateCredentialResponse.Builder().build())
            else callback.onResult(builder.build())
        } catch (t: Throwable) {
            callback.onResult(BeginCreateCredentialResponse.Builder().build())
        }
    }

    override fun onClearCredentialStateRequest(
        request: ProviderClearCredentialStateRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<Void?, ClearCredentialException>
    ) {
        // The app itself decides what to clear on sign-out; the provider keeps
        // no per-caller state, so there is nothing to clear here.
        callback.onResult(null)
    }

    /** Offers an "unlock" authentication action while the vault is locked. */
    private fun lockedResponse(): BeginGetCredentialResponse {
        val intent = Intent(this, `in`.evorez.vault.app.MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = PendingIntent.getActivity(
            this, 4701, intent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val action = androidx.credentials.provider.AuthenticationAction.Builder("Unlock Evorez Vault", pi).build()
        return BeginGetCredentialResponse.Builder().addAuthenticationAction(action).build()
    }

    /**
     * The verified origin for the calling app. A privileged browser sets the
     * origin on the request; we only trust it when the browser matches our own
     * pinned allowlist (see [OriginAllowlist]). Otherwise the origin is the
     * calling package's apk-key-hash, and we derive the site from the package
     * only when it is the browser we trust — for native apps, an
     * `android:apk-key-hash:` origin is not a web origin, so passkeys bound to
     * a domain are never offered to an unverified native app.
     */
    private fun originOf(appInfo: CallingAppInfo?, candidateQueryData: android.os.Bundle?): String? {
        if (appInfo == null) return null
        val allowlist = OriginAllowlist.privilegedAllowlistJson(this)
        if (allowlist != null) {
            val origin = runCatching { appInfo.getOrigin(allowlist) }.getOrNull()
            if (!origin.isNullOrBlank()) return origin
        }
        // Non-privileged caller: the origin is the calling app's apk-key-hash.
        return runCatching { OriginAllowlist.apkKeyHashOrigin(appInfo) }.getOrNull()
    }
}
