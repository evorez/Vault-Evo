package `in`.evorez.vault.app.credentials

import android.app.PendingIntent
import android.content.Context
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPasswordOption
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.PasswordCredentialEntry
import androidx.credentials.provider.PublicKeyCredentialEntry
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.webauthn.CredentialProviderPolicy
import `in`.evorez.vault.core.webauthn.WebAuthnMessages

/**
 * Builds the query-phase response for a [BeginGetCredentialRequest].
 *
 * Shared by [EvorezCredentialProviderService] (already unlocked) and
 * [CredentialUnlockActivity] (unlocked during the request), so both paths offer
 * exactly the same entries under the same origin checks.
 *
 * Every credential is gated on the origin the system reports for the caller:
 * a browser must be one the user pinned (via [OriginAllowlist]) for the
 * request's own website to be trusted; a native app only ever yields an
 * `android:apk-key-hash:` origin, which never matches a domain-bound passkey.
 */
object GetResponseBuilder {

    fun build(context: Context, request: BeginGetCredentialRequest, vault: Vault): BeginGetCredentialResponse {
        val builder = BeginGetCredentialResponse.Builder()
        var added = 0
        for (option in request.beginGetCredentialOptions) {
            when (option) {
                is BeginGetPublicKeyCredentialOption -> {
                    val origin = originOf(context, request.callingAppInfo)
                    val parsed = WebAuthnMessages.parseRequestOptions(option.requestJson, origin)
                    val rp = parsed?.rpId ?: continue
                    if (origin == null || !`in`.evorez.vault.core.webauthn.PasskeyOps.originAllowed(origin, rp)) continue
                    for (entry in CredentialProviderPolicy.passkeyEntries(vault, rp, origin)) {
                        val item = CredentialProviderPolicy.passkeyFor(vault, entry.itemId) ?: continue
                        val intent = CredentialResultActivity.intentForGet(
                            context, item.id, rp, option.requestJson, origin, option.id
                        )
                        val pi = PendingIntent.getActivity(
                            context, item.id.hashCode(), intent,
                            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                        )
                        builder.addCredentialEntry(
                            PublicKeyCredentialEntry.Builder(
                                context,
                                item.passkey?.userName?.ifBlank { item.title } ?: item.title,
                                pi,
                                option
                            ).setDisplayName(item.passkey?.userDisplayName ?: item.title).build()
                        )
                        added++
                    }
                }
                is BeginGetPasswordOption -> {
                    val origin = originOf(context, request.callingAppInfo)
                    val rp = CredentialProviderPolicy.rpFor(origin) ?: continue
                    for (entry in CredentialProviderPolicy.passwordEntries(vault, rp, origin)) {
                        val login = CredentialProviderPolicy.loginFor(vault, entry.itemId) ?: continue
                        val intent = CredentialResultActivity.intentForPasswordGet(
                            context, login.id, rp, origin, option.id
                        )
                        val pi = PendingIntent.getActivity(
                            context, login.id.hashCode(), intent,
                            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                        )
                        builder.addCredentialEntry(
                            PasswordCredentialEntry.Builder(
                                context,
                                login.username.ifEmpty { login.email }.ifEmpty { login.title },
                                pi,
                                option
                            ).setDisplayName(login.title).build()
                        )
                        added++
                    }
                }
            }
        }
        if (added == 0) return BeginGetCredentialResponse.Builder().build()
        return builder.build()
    }

    /**
     * The verified origin for a caller. A privileged browser's origin is only
     * accepted when the browser matches our pinned allowlist; otherwise the
     * origin is the calling app's apk-key-hash, which cannot match a domain.
     */
    fun originOf(context: Context, appInfo: CallingAppInfo?): String? {
        if (appInfo == null) return null
        val allowlist = OriginAllowlist.privilegedAllowlistJson(context)
        if (allowlist != null) {
            val origin = runCatching { appInfo.getOrigin(allowlist) }.getOrNull()
            if (!origin.isNullOrBlank()) return origin
        }
        return runCatching { OriginAllowlist.apkKeyHashOrigin(appInfo) }.getOrNull()
    }
}
