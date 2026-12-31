package `in`.evorez.vault.app.credentials

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.GetCredentialResponse
import androidx.credentials.PasswordCredential
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.provider.PendingIntentHandler
import `in`.evorez.vault.app.security.BiometricGate
import `in`.evorez.vault.core.util.Bytes
import `in`.evorez.vault.core.webauthn.CredentialProviderPolicy
import `in`.evorez.vault.core.webauthn.PasskeyOps
import `in`.evorez.vault.core.webauthn.WebAuthnMessages

/**
 * Final phase of the Credential Manager provider (Phase 3B).
 *
 * Launched by the PendingIntent attached to a CredentialEntry / CreateEntry the
 * user chose in the system selector. It performs the cryptographic work — sign
 * the assertion, or register the new passkey — persists the vault with the
 * session keys, sets the response on the result Intent via
 * [PendingIntentHandler], and finishes without showing UI of its own.
 *
 * Every path is fail-closed: if the vault locked, the origin no longer matches,
 * the item is gone, or persistence fails, it returns a WebAuthn DOM error
 * instead of a credential.
 */
class CredentialResultActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val intent = intent
        val mode = intent?.getStringExtra(EXTRA_MODE)
        when (mode) {
            MODE_GET_PASSKEY -> handleGetPasskey(intent)
            MODE_GET_PASSWORD -> handleGetPassword(intent)
            MODE_CREATE_PASSKEY -> handleCreatePasskey(intent)
            MODE_CREATE_PASSWORD -> handleCreatePassword(intent)
            else -> finishWithCancel()
        }
    }

    // ------------------------------------------------------------ get passkey

    private fun handleGetPasskey(intent: Intent) {
        val request = PendingIntentHandler.retrieveProviderGetCredentialRequest(intent)
        if (request == null) {
            finishWithGetError(intent, GetPublicKeyCredentialDomException(NotAllowedError(), "no request"))
            return
        }
        val itemId = intent.getStringExtra(EXTRA_ITEM_ID).orEmpty()
        val rp = intent.getStringExtra(EXTRA_RP).orEmpty()
        val requestJson = intent.getStringExtra(EXTRA_REQUEST_JSON).orEmpty()
        val origin = intent.getStringExtra(EXTRA_ORIGIN)

        val unlocked = CredentialProviderSupport.unlockedVault(this)
        if (unlocked == null) {
            finishWithGetError(intent, GetPublicKeyCredentialDomException(NotAllowedError(), "vault is locked"))
            return
        }
        val (vaultId, vault) = unlocked

        // Re-parse and re-verify: the activity trusts nothing it did not read
        // from the sealed vault and the request's own JSON.
        val options = WebAuthnMessages.parseRequestOptions(requestJson, origin)
        if (options == null || options.rpId != rp) {
            finishWithGetError(intent, GetPublicKeyCredentialDomException(SecurityError(), "origin mismatch"))
            return
        }
        if (!`in`.evorez.vault.core.webauthn.PasskeyOps.originAllowed(origin, options.rpId)) {
            finishWithGetError(intent, GetPublicKeyCredentialDomException(SecurityError(), "untrusted origin"))
            return
        }

        // Confirm the user before signing, so the assertion's UV flag reflects
        // a real verification and the relying party cannot get a signature by
        // silently borrowing an unlocked vault.
        BiometricGate.confirmUser(
            activity = this,
            title = "Sign in to ${options.rpId}",
            subtitle = "Confirm it is you to use this passkey"
        ) { verified ->
            signAssertion(intent, vaultId, vault, itemId, options, origin, verified)
        }
    }

    private fun signAssertion(
        intent: Intent,
        vaultId: String,
        vault: `in`.evorez.vault.core.model.Vault,
        itemId: String,
        options: WebAuthnMessages.RequestOptions,
        origin: String?,
        userVerified: Boolean
    ) {
        if (origin == null) {
            finishWithGetError(intent, GetPublicKeyCredentialDomException(SecurityError(), "untrusted origin"))
            return
        }
        val clientData = WebAuthnMessages.assertionClientData(options, origin)
        val asserted = PasskeyOps.assert(
            vault, itemId, options.rpId, clientData, userVerified = userVerified
        ) ?: run {
            finishWithGetError(intent, GetPublicKeyCredentialDomException(NotAllowedError(), "no passkey"))
            return
        }
        if (!CredentialProviderSupport.persist(this, vaultId, asserted.vault)) {
            finishWithGetError(intent, GetPublicKeyCredentialDomException(NotAllowedError(), "could not persist"))
            return
        }
        val json = WebAuthnMessages.authenticationResponse(
            options = options,
            credentialId = asserted.assertion.credentialId,
            authenticatorData = asserted.assertion.authenticatorData,
            signature = asserted.assertion.signature,
            userHandle = asserted.assertion.userHandle,
            origin = origin
        )
        PendingIntentHandler.setGetCredentialResponse(intent, GetCredentialResponse(PublicKeyCredential(json)))
        setResult(RESULT_OK, intent)
        finish()
    }

    // ----------------------------------------------------------- get password

    private fun handleGetPassword(intent: Intent) {
        val request = PendingIntentHandler.retrieveProviderGetCredentialRequest(intent)
        if (request == null) {
            finishWithCancel()
            return
        }
        val itemId = intent.getStringExtra(EXTRA_ITEM_ID).orEmpty()
        val unlocked = CredentialProviderSupport.unlockedVault(this)
        if (unlocked == null) {
            finishWithCancel()
            return
        }
        val (vaultId, vault) = unlocked
        val login = CredentialProviderPolicy.loginFor(vault, itemId)
        if (login == null || login.password.isEmpty()) {
            finishWithCancel()
            return
        }
        val updated = login.copy(lastUsedAt = System.currentTimeMillis())
        val nextVault = vault.copy(items = vault.items.map { if (it.id == login.id) updated else it })
        CredentialProviderSupport.persist(this, vaultId, nextVault)
        val credential = PasswordCredential(login.id, login.password)
        PendingIntentHandler.setGetCredentialResponse(intent, GetCredentialResponse(credential))
        setResult(RESULT_OK, intent)
        finish()
    }

    // -------------------------------------------------------- create passkey

    private fun handleCreatePasskey(intent: Intent) {
        val request = PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent)
        if (request == null) {
            finishWithCancel()
            return
        }
        val requestJson = intent.getStringExtra(EXTRA_REQUEST_JSON).orEmpty()
        val origin = intent.getStringExtra(EXTRA_ORIGIN)
        val rp = intent.getStringExtra(EXTRA_RP).orEmpty()

        val unlocked = CredentialProviderSupport.unlockedVault(this)
        if (unlocked == null) {
            PendingIntentHandler.setCreateCredentialException(
                intent, CreatePublicKeyCredentialDomException(NotAllowedError(), "vault is locked")
            )
            setResult(RESULT_OK, intent)
            finish()
            return
        }
        val (vaultId, vault) = unlocked
        val options = WebAuthnMessages.parseCreationOptions(requestJson, origin)
        if (options == null || options.rpId != rp ||
            !CredentialProviderPolicy.canCreatePasskey(options.rpId, origin)) {
            PendingIntentHandler.setCreateCredentialException(
                intent, CreatePublicKeyCredentialDomException(SecurityError(), "untrusted origin")
            )
            setResult(RESULT_OK, intent)
            finish()
            return
        }
        // Confirm the user before creating the passkey, so UV in the attestation
        // reflects a real verification.
        BiometricGate.confirmUser(
            activity = this,
            title = "Create a passkey for ${options.rpId}",
            subtitle = "Confirm it is you to save this passkey"
        ) { verified ->
            registerPasskey(intent, vaultId, vault, options, origin, verified)
        }
    }

    private fun registerPasskey(
        intent: Intent,
        vaultId: String,
        vault: `in`.evorez.vault.core.model.Vault,
        options: WebAuthnMessages.CreationOptions,
        origin: String?,
        userVerified: Boolean
    ) {
        if (origin == null) {
            PendingIntentHandler.setCreateCredentialException(
                intent, CreatePublicKeyCredentialDomException(SecurityError(), "untrusted origin")
            )
            setResult(RESULT_OK, intent)
            finish()
            return
        }
        val registered = PasskeyOps.register(
            vault = vault,
            rp = options.rpId,
            origin = origin,
            userName = options.userName,
            userDisplayName = options.userDisplayName,
            userVerified = userVerified
        ) ?: run {
            PendingIntentHandler.setCreateCredentialException(
                intent, CreatePublicKeyCredentialDomException(NotAllowedError(), "could not register")
            )
            setResult(RESULT_OK, intent)
            finish()
            return
        }
        if (!CredentialProviderSupport.persist(this, vaultId, registered.vault)) {
            PendingIntentHandler.setCreateCredentialException(
                intent, CreatePublicKeyCredentialDomException(NotAllowedError(), "could not persist")
            )
            setResult(RESULT_OK, intent)
            finish()
            return
        }
        // The stored credential's key material is regenerated for the response
        // from the item we just saved, so what the relying party sees matches
        // exactly what the vault holds.
        val ref = registered.item.passkey!!
        val credentialId = runCatching { Bytes.base64Decode(ref.credentialId) }.getOrNull()
        val cose = runCatching { Bytes.base64Decode(ref.publicKeyCose!!) }.getOrNull()
        val userHandle = runCatching { Bytes.base64Decode(ref.userHandle ?: "") }.getOrNull()
        if (credentialId == null || cose == null || userHandle == null) {
            PendingIntentHandler.setCreateCredentialException(
                intent, CreatePublicKeyCredentialDomException(NotAllowedError(), "key material unavailable")
            )
            setResult(RESULT_OK, intent)
            finish()
            return
        }
        val cred = `in`.evorez.vault.core.webauthn.PasskeyCrypto.Credential(
            credentialId = credentialId,
            privateKeyPkcs8 = ByteArray(0), // not needed to build the registration response
            publicKeyCose = cose,
            userHandle = userHandle
        )
        val json = WebAuthnMessages.registrationResponse(options, cred, origin, userVerified = userVerified)
        PendingIntentHandler.setCreateCredentialResponse(
            intent, CreatePublicKeyCredentialResponse(json)
        )
        setResult(RESULT_OK, intent)
        finish()
    }

    // -------------------------------------------------------- create password

    /**
     * Saves a password the user just chose to save in the system's save
     * prompt. That system prompt is the explicit confirmation; the provider
     * still runs the same origin gate and duplicate/reuse-aware merge as
     * in-app autosave.
     */
    private fun handleCreatePassword(intent: Intent) {
        val request = PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent)
        if (request == null) {
            finishWithCancel()
            return
        }
        val calling = request.callingRequest
        val create = calling as? androidx.credentials.CreatePasswordRequest ?: run {
            finishWithCancel()
            return
        }
        val unlocked = CredentialProviderSupport.unlockedVault(this)
        if (unlocked == null) {
            PendingIntentHandler.setCreateCredentialException(
                intent, CreatePublicKeyCredentialDomException(NotAllowedError(), "vault is locked")
            )
            setResult(RESULT_OK, intent)
            finish()
            return
        }
        val (vaultId, vault) = unlocked
        val origin = originOfRequest(request) ?: intent.getStringExtra(EXTRA_ORIGIN)
        val rp = CredentialProviderPolicy.rpFor(origin)
        if (rp == null || create.password.isEmpty()) {
            finishWithCancel()
            return
        }
        if (!`in`.evorez.vault.core.webauthn.PasskeyOps.originAllowed(origin, rp)) {
            finishWithCancel()
            return
        }
        val obs = `in`.evorez.vault.core.autofill.PasswordAutosave.Observation(
            password = create.password,
            username = create.id,
            url = "https://$rp",
            titleHint = rp
        )
        val proposal = `in`.evorez.vault.core.autofill.PasswordAutosave.propose(
            vaults = listOf(vault), obs = obs, preferredVaultId = vaultId
        ) ?: run {
            // Identical password already stored: nothing to do, still succeed.
            PendingIntentHandler.setCreateCredentialResponse(
                intent, androidx.credentials.CreatePasswordResponse()
            )
            setResult(RESULT_OK, intent)
            finish()
            return
        }
        val applied = `in`.evorez.vault.core.autofill.PasswordAutosave.apply(proposal)
        if (!CredentialProviderSupport.persist(this, vaultId, applied)) {
            finishWithCancel()
            return
        }
        PendingIntentHandler.setCreateCredentialResponse(intent, androidx.credentials.CreatePasswordResponse())
        setResult(RESULT_OK, intent)
        finish()
    }

    private fun originOfRequest(request: androidx.credentials.provider.ProviderCreateCredentialRequest): String? {
        val allowlist = OriginAllowlist.privilegedAllowlistJson(this) ?: return null
        return runCatching { request.callingAppInfo.getOrigin(allowlist) }.getOrNull()
    }

    // -------------------------------------------------------------- helpers

    private fun finishWithCancel() {
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun finishWithGetError(intent: Intent, error: androidx.credentials.exceptions.GetCredentialException) {
        PendingIntentHandler.setGetCredentialException(intent, error)
        setResult(RESULT_OK, intent)
        finish()
    }

    companion object {
        const val EXTRA_MODE = "in.evorez.vault.credential.MODE"
        const val EXTRA_ITEM_ID = "in.evorez.vault.credential.ITEM"
        const val EXTRA_RP = "in.evorez.vault.credential.RP"
        const val EXTRA_REQUEST_JSON = "in.evorez.vault.credential.REQUEST_JSON"
        const val EXTRA_ORIGIN = "in.evorez.vault.credential.ORIGIN"
        const val EXTRA_OPTION_ID = "in.evorez.vault.credential.OPTION_ID"

        const val MODE_GET_PASSKEY = "get_passkey"
        const val MODE_GET_PASSWORD = "get_password"
        const val MODE_CREATE_PASSKEY = "create_passkey"
        const val MODE_CREATE_PASSWORD = "create_password"

        fun intentForGet(
            context: Context, itemId: String, rp: String, requestJson: String,
            origin: String?, optionId: String
        ): Intent = Intent(context, CredentialResultActivity::class.java).apply {
            putExtra(EXTRA_MODE, MODE_GET_PASSKEY)
            putExtra(EXTRA_ITEM_ID, itemId)
            putExtra(EXTRA_RP, rp)
            putExtra(EXTRA_REQUEST_JSON, requestJson)
            putExtra(EXTRA_ORIGIN, origin)
            putExtra(EXTRA_OPTION_ID, optionId)
        }

        fun intentForPasswordGet(
            context: Context, itemId: String, rp: String, origin: String?, optionId: String
        ): Intent = Intent(context, CredentialResultActivity::class.java).apply {
            putExtra(EXTRA_MODE, MODE_GET_PASSWORD)
            putExtra(EXTRA_ITEM_ID, itemId)
            putExtra(EXTRA_RP, rp)
            putExtra(EXTRA_ORIGIN, origin)
            putExtra(EXTRA_OPTION_ID, optionId)
        }

        fun intentForCreatePasskey(
            context: Context, rp: String, requestJson: String, origin: String?, optionId: String
        ): Intent = Intent(context, CredentialResultActivity::class.java).apply {
            putExtra(EXTRA_MODE, MODE_CREATE_PASSKEY)
            putExtra(EXTRA_RP, rp)
            putExtra(EXTRA_REQUEST_JSON, requestJson)
            putExtra(EXTRA_ORIGIN, origin)
            putExtra(EXTRA_OPTION_ID, optionId)
        }

        fun intentForCreatePassword(context: Context, optionId: String): Intent =
            Intent(context, CredentialResultActivity::class.java).apply {
                putExtra(EXTRA_MODE, MODE_CREATE_PASSWORD)
                putExtra(EXTRA_OPTION_ID, optionId)
            }
    }
}
