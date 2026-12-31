package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.webauthn.PasskeyCrypto
import `in`.evorez.vault.core.webauthn.WebAuthnMessages

/**
 * WebAuthn message construction (Phase 3B).
 *
 * Verifies the JSON/CBOR a relying party parses: registration options
 * parsing, clientDataJSON, attestationObject structure, and assertion
 * response shape.
 */
object WebAuthnMessagesTests {

    fun register() {

        Check.test("creation options are parsed from the request JSON") {
            val json = """
                {"rp":{"id":"github.com","name":"GitHub"},
                 "user":{"id":"dXNlcg","name":"alice@example.com","displayName":"Alice"},
                 "challenge":"Y2hhbGxlbmdl","pubKeyCredParams":[{"type":"public-key","alg":-7}]}
            """.trimIndent()
            val o = WebAuthnMessages.parseCreationOptions(json, "https://github.com")!!
            Check.eq("github.com", o.rpId)
            Check.eq("GitHub", o.rpName)
            Check.eq("alice@example.com", o.userName)
            Check.eq("Y2hhbGxlbmdl", o.challenge)
            Check.truth(WebAuthnMessages.parseCreationOptions("not json", null) == null)
            Check.truth(WebAuthnMessages.parseCreationOptions("{}", null) == null)
        }

        Check.test("registration response carries valid clientDataJSON and attestationObject") {
            val cred = PasskeyCrypto.generateCredential()
            val o = WebAuthnMessages.CreationOptions(
                rpId = "github.com", rpName = "GitHub", challenge = "Y2hhbGxlbmdl",
                userId = "dXNlcg", userName = "alice", userDisplayName = "Alice", origin = "https://github.com"
            )
            val json = WebAuthnMessages.registrationResponse(o, cred, "https://github.com")
            Check.truth(json.contains("\"id\":\"" + WebAuthnMessages.b64url(cred.credentialId) + "\""))
            Check.truth(json.contains("\"type\":\"public-key\""))
            Check.truth(json.contains("\"attestationObject\":"))
            Check.truth(json.contains("\"clientDataJSON\":"))

            val cd = WebAuthnMessages.clientDataJSON("webauthn.create", o.challenge, "https://github.com")
            val cdObj = `in`.evorez.vault.core.json.Json.parse(cd) as Map<*, *>
            Check.eq("webauthn.create", cdObj["type"])
            Check.eq("Y2hhbGxlbmdl", cdObj["challenge"])
            Check.eq("https://github.com", cdObj["origin"])
            Check.eq(false, cdObj["crossOrigin"])

            val att = WebAuthnMessages.attestationObject(cred, "github.com", 0, 0x45)
            // CBOR map header for 3 entries, then key "fmt" text "none".
            Check.eq(0xA3, att[0].toInt() and 0xFF)
            Check.eq(0x63, att[1].toInt() and 0xFF) // text(3)
            Check.eq('f'.code, att[2].toInt())
        }

        Check.test("registration authenticator data begins with the rpId hash and flags") {
            val cred = PasskeyCrypto.generateCredential()
            val auth = WebAuthnMessages.registrationAuthData(cred, "github.com", 7, 0x45)
            val rpHash = `in`.evorez.vault.core.crypto.Crypto.sha256("github.com".toByteArray())
            Check.truth(auth.copyOfRange(0, 32).contentEquals(rpHash))
            Check.eq(0x45, auth[32].toInt())
            Check.eq(0, auth[33].toInt()); Check.eq(0, auth[34].toInt())
            Check.eq(0, auth[35].toInt()); Check.eq(7, auth[36].toInt())
            // 32 + 1 + 4 + 16 + 2 + credId(16) + COSE key
            Check.truth(auth.size > 32 + 1 + 4 + 16 + 2 + 16)
        }

        Check.test("request options are parsed including allowCredentials") {
            val json = """
                {"challenge":"Y2hhbGxlbmdl","rpId":"github.com",
                 "allowCredentials":[{"type":"public-key","id":"abc"},{"type":"public-key","id":"def"}]}
            """.trimIndent()
            val o = WebAuthnMessages.parseRequestOptions(json, "https://github.com")!!
            Check.eq("github.com", o.rpId)
            Check.eq(listOf("abc", "def"), o.allowCredentialIds)
            Check.truth(WebAuthnMessages.parseRequestOptions("{}", null) == null)
        }

        Check.test("authentication response contains the assertion fields and verifies") {
            val cred = PasskeyCrypto.generateCredential()
            val o = WebAuthnMessages.RequestOptions(
                rpId = "github.com", challenge = "Y2hhbGxlbmdl",
                allowCredentialIds = listOf(WebAuthnMessages.b64url(cred.credentialId)),
                origin = "https://github.com"
            )
            val clientData = WebAuthnMessages.assertionClientData(o, "https://github.com")
            val authData = PasskeyCrypto.authenticatorDataForAssertion("github.com", 1)
            val sig = PasskeyCrypto.signAssertion(cred.privateKeyPkcs8, authData, clientData)
            val json = WebAuthnMessages.authenticationResponse(
                o, WebAuthnMessages.b64url(cred.credentialId), authData, sig,
                WebAuthnMessages.b64url(cred.userHandle), "https://github.com"
            )
            Check.truth(json.contains("\"authenticatorData\":"))
            Check.truth(json.contains("\"signature\":"))
            Check.truth(json.contains("\"userHandle\":"))
            Check.truth(!json.contains("null"), "no placeholder artifacts: $json")
            // Re-verify from the JSON fields as a relying party would.
            val parsed = `in`.evorez.vault.core.json.Json.parse(json) as Map<*, *>
            val resp = parsed["response"] as Map<*, *>
            val sigBytes = WebAuthnMessages.b64urlDecode(resp["signature"] as String)
            val cdBytes = WebAuthnMessages.b64urlDecode(resp["clientDataJSON"] as String)
            val adBytes = WebAuthnMessages.b64urlDecode(resp["authenticatorData"] as String)
            Check.truth(PasskeyCrypto.verifyAssertion(cred.publicKeyCose, adBytes, cdBytes, sigBytes))
        }


        Check.test("user verification flag reflects whether the user actually verified") {
            // Assertion authData flag byte (offset 32) must carry UV only when verified.
            val uv = PasskeyCrypto.authenticatorDataForAssertion("example.com", 1, userPresent = true, userVerified = true)
            val noUv = PasskeyCrypto.authenticatorDataForAssertion("example.com", 1, userPresent = true, userVerified = false)
            Check.eq(0x05, uv[32].toInt() and 0xFF, "UP|UV set")
            Check.eq(0x01, noUv[32].toInt() and 0xFF, "only UP set when not verified")
        }
        Check.test("b64url is unpadded and round-trips") {
            val bytes = byteArrayOf(1, 2, 3, 4, 5)
            val enc = WebAuthnMessages.b64url(bytes)
            Check.truth(!enc.contains("="))
            Check.truth(WebAuthnMessages.b64urlDecode(enc).contentEquals(bytes))
        }
    }
}
