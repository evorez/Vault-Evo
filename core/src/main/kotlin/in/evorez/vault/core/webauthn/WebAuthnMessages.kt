package `in`.evorez.vault.core.webauthn

import `in`.evorez.vault.core.util.Bytes

/**
 * WebAuthn message construction for the credential provider (Phase 3B).
 *
 * These are the exact JSON / CBOR structures a relying party parses from a
 * Credential Manager response (`registrationResponseJson` for
 * `CreatePublicKeyCredentialResponse`, `authenticationResponseJson` for
 * `PublicKeyCredential`). They are built here, in pure Kotlin, so they can be
 * verified on the host; the Android provider only supplies the request fields.
 *
 * Nothing here invents cryptography: the signature and public key come from
 * [PasskeyCrypto] (standard ES256 via the platform provider).
 */
object WebAuthnMessages {

    /** Base64url without padding (WebAuthn wire encoding). */
    fun b64url(bytes: ByteArray): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun b64urlDecode(text: String): ByteArray =
        java.util.Base64.getUrlDecoder().decode(text.trim().trimEnd('='))

    // ------------------------------------------------------------------- CBOR

    /** Minimal CBOR writer for the types WebAuthn/CODES use. */
    object Cbor {
        fun bytes(value: ByteArray): ByteArray {
            val out = ArrayList<Byte>(value.size + 4)
            writeHeader(out, 0x40, value.size)
            value.forEach { out.add(it) }
            return out.toByteArray()
        }

        fun text(value: String): ByteArray {
            val b = value.toByteArray(Charsets.UTF_8)
            val out = ArrayList<Byte>(b.size + 4)
            writeHeader(out, 0x60, b.size)
            b.forEach { out.add(it) }
            return out.toByteArray()
        }

        fun map(entries: List<Pair<ByteArray, ByteArray>>): ByteArray {
            val out = ArrayList<Byte>()
            writeHeader(out, 0xA0, entries.size)
            for ((k, v) in entries) {
                k.forEach { out.add(it) }
                v.forEach { out.add(it) }
            }
            return out.toByteArray()
        }

        /** CBOR unsigned integer (used for map keys). */
        fun uint(value: Int): ByteArray {
            val out = ArrayList<Byte>()
            writeHeader(out, 0x00, value)
            return out.toByteArray()
        }

        /** CBOR text map key. */
        fun key(text: String): ByteArray = text(text)

        private fun writeHeader(out: ArrayList<Byte>, major: Int, value: Int) {
            val m = major and 0xE0
            when {
                value < 24 -> out.add((m or value).toByte())
                value < 0x100 -> { out.add((m or 24).toByte()); out.add(value.toByte()) }
                value < 0x10000 -> {
                    out.add((m or 25).toByte())
                    out.add((value ushr 8).toByte()); out.add(value.toByte())
                }
                else -> {
                    out.add((m or 26).toByte())
                    out.add((value ushr 24).toByte()); out.add((value ushr 16).toByte())
                    out.add((value ushr 8).toByte()); out.add(value.toByte())
                }
            }
        }
    }

    // ------------------------------------------------------------- registration

    data class CreationOptions(
        val rpId: String,
        val rpName: String,
        val challenge: String,
        val userId: String,
        val userName: String,
        val userDisplayName: String,
        val origin: String?
    )

    /**
     * Parses the `PublicKeyCredentialCreationOptions` JSON the system passes in
     * `BeginCreatePublicKeyCredentialRequest.requestJson`, plus the verified
     * origin the system reported for the calling app.
     */
    fun parseCreationOptions(requestJson: String, origin: String?): CreationOptions? {
        val obj = runCatching { `in`.evorez.vault.core.json.Json.parse(requestJson) as? Map<String, Any?> }.getOrNull()
            ?: return null
        val rp = obj["rp"] as? Map<String, Any?> ?: return null
        val user = obj["user"] as? Map<String, Any?> ?: return null
        val rpId = (rp["id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val challenge = (obj["challenge"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        return CreationOptions(
            rpId = rpId,
            rpName = (rp["name"] as? String) ?: rpId,
            challenge = challenge,
            userId = (user["id"] as? String) ?: "",
            userName = (user["name"] as? String) ?: "",
            userDisplayName = (user["displayName"] as? String) ?: (user["name"] as? String) ?: "",
            origin = origin
        )
    }

    /** The clientDataJSON for a registration ceremony. */
    fun clientDataJSON(type: String, challenge: String, origin: String): String =
        "{\"type\":\"$type\",\"challenge\":\"$challenge\",\"origin\":\"${jsonEscape(origin)}\",\"crossOrigin\":false}"

    /**
     * `attestationObject` CBOR for an ES256 credential with `fmt: "none"`:
     * `{fmt: "none", attStmt: {}, authData: <bytes>}`.
     */
    fun attestationObject(credential: PasskeyCrypto.Credential, rpId: String, signCount: Int, flags: Int): ByteArray {
        val authData = registrationAuthData(credential, rpId, signCount, flags)
        return Cbor.map(
            listOf(
                Cbor.key("fmt") to Cbor.text("none"),
                Cbor.key("attStmt") to Cbor.map(emptyList()),
                Cbor.key("authData") to Cbor.bytes(authData)
            )
        )
    }

    /**
     * Registration authenticator data:
     * rpIdHash(32) || flags(1) || signCount(4) || aaguid(16) || credIdLen(2) ||
     * credentialId || COSE public key.
     */
    fun registrationAuthData(credential: PasskeyCrypto.Credential, rpId: String, signCount: Int, flags: Int): ByteArray {
        val rpHash = `in`.evorez.vault.core.crypto.Crypto.sha256(rpId.toByteArray(Charsets.UTF_8))
        val aaguid = ByteArray(16) // all-zero: no attestation / software credential
        val id = credential.credentialId
        val out = java.io.ByteArrayOutputStream()
        out.write(rpHash)
        out.write(flags)
        out.write((signCount ushr 24) and 0xFF)
        out.write((signCount ushr 16) and 0xFF)
        out.write((signCount ushr 8) and 0xFF)
        out.write(signCount and 0xFF)
        out.write(aaguid)
        out.write((id.size ushr 8) and 0xFF)
        out.write(id.size and 0xFF)
        out.write(id)
        out.write(credential.publicKeyCose)
        return out.toByteArray()
    }

    /** `registrationResponseJson` returned to the relying party. */
    fun registrationResponse(
        options: CreationOptions,
        credential: PasskeyCrypto.Credential,
        origin: String,
        signCount: Int = 0,
        userVerified: Boolean = true
    ): String {
        val clientData = clientDataJSON("webauthn.create", options.challenge, origin)
        // UP always; UV only when the user actually verified; AT (attested
        // credential data included).
        val flags = 0x01 or (if (userVerified) 0x04 else 0) or 0x40
        val att = attestationObject(credential, options.rpId, signCount, flags)
        val credId = b64url(credential.credentialId)
        val sb = StringBuilder()
        sb.append("{")
        sb.append("\"id\":\"").append(credId).append("\",")
        sb.append("\"rawId\":\"").append(credId).append("\",")
        sb.append("\"type\":\"public-key\",")
        sb.append("\"authenticatorAttachment\":\"platform\",")
        sb.append("\"response\":{")
        sb.append("\"clientDataJSON\":\"").append(b64url(clientData.toByteArray(Charsets.UTF_8))).append("\",")
        sb.append("\"attestationObject\":\"").append(b64url(att)).append("\"")
        sb.append("},")
        sb.append("\"clientExtensionResults\":{}")
        sb.append("}")
        return sb.toString()
    }

    // ------------------------------------------------------------- authentication

    data class RequestOptions(
        val rpId: String,
        val challenge: String,
        val allowCredentialIds: List<String>,
        val origin: String?
    )

    /** Parses `PublicKeyCredentialRequestOptions` JSON. */
    fun parseRequestOptions(requestJson: String, origin: String?): RequestOptions? {
        val obj = runCatching { `in`.evorez.vault.core.json.Json.parse(requestJson) as? Map<String, Any?> }.getOrNull()
            ?: return null
        val challenge = (obj["challenge"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val rpId = (obj["rpId"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val allow = (obj["allowCredentials"] as? List<*>)?.mapNotNull { entry ->
            ((entry as? Map<*, *>)?.get("id") as? String)?.takeIf { it.isNotBlank() }
        } ?: emptyList()
        return RequestOptions(rpId = rpId, challenge = challenge, allowCredentialIds = allow, origin = origin)
    }

    /** `authenticationResponseJson` returned to the relying party. */
    fun authenticationResponse(
        options: RequestOptions,
        credentialId: String,
        authenticatorData: ByteArray,
        signature: ByteArray,
        userHandle: String?,
        origin: String
    ): String {
        val clientData = clientDataJSON("webauthn.get", options.challenge, origin)
        val inner = StringBuilder()
        inner.append("\"clientDataJSON\":\"").append(b64url(clientData.toByteArray(Charsets.UTF_8))).append("\",")
        inner.append("\"authenticatorData\":\"").append(b64url(authenticatorData)).append("\",")
        inner.append("\"signature\":\"").append(b64url(signature)).append("\"")
        if (userHandle != null) inner.append(",\"userHandle\":\"").append(userHandle).append("\"")
        val sb = StringBuilder()
        sb.append("{")
        sb.append("\"id\":\"").append(credentialId).append("\",")
        sb.append("\"rawId\":\"").append(credentialId).append("\",")
        sb.append("\"type\":\"public-key\",")
        sb.append("\"authenticatorAttachment\":\"platform\",")
        sb.append("\"response\":{").append(inner).append("},")
        sb.append("\"clientExtensionResults\":{}")
        sb.append("}")
        return sb.toString()
    }

    /** The clientDataJSON bytes corresponding to [authenticationResponse]'s response. */
    fun assertionClientData(options: RequestOptions, origin: String): ByteArray =
        clientDataJSON("webauthn.get", options.challenge, origin).toByteArray(Charsets.UTF_8)

    /** Minimal JSON string escaping for the origin field. */
    private fun jsonEscape(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.toString()
    }
}
