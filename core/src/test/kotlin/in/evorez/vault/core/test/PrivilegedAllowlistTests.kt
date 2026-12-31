package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.webauthn.PrivilegedAllowlist

/**
 * Phase 3B: the privileged-caller allowlist that gates Credential Manager
 * origin trust. If this JSON is malformed or too permissive, an untrusted app
 * could claim any web origin — so its shape is pinned here.
 */
object PrivilegedAllowlistTests {

    private const val FP = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    fun register() {

        Check.test("allowlist is null when no browser is pinned") {
            Check.truth(PrivilegedAllowlist.json(emptyList()) == null, "no pins -> no allowlist")
            Check.truth(
                PrivilegedAllowlist.json(listOf(PrivilegedAllowlist.Browser("com.x", emptySet()))) == null,
                "a browser with no fingerprints contributes nothing"
            )
        }

        Check.test("a pinned browser becomes a properly shaped allowlist entry") {
            val json = PrivilegedAllowlist.json(
                listOf(PrivilegedAllowlist.Browser("com.brave.browser", setOf(FP)))
            )!!
            Check.truth(json.startsWith("{\"apps\":["), "top-level apps array: $json")
            Check.truth(json.contains("\"type\":\"android\""), "android caller type")
            Check.truth(json.contains("\"package_name\":\"com.brave.browser\""), "package name")
            Check.truth(json.contains("\"build\":\"release\""), "build marker")
            Check.truth(
                json.contains("\"cert_fingerprint_sha256\":\"01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF\""),
                "colonised upper-case fingerprint: $json"
            )
        }

        Check.test("fingerprints are normalised and colons/whitespace tolerated") {
            Check.eq(FP, PrivilegedAllowlist.normalise("01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF"))
            Check.eq(FP, PrivilegedAllowlist.normalise("  01 23 45 67 89 AB CD EF 01 23 45 67 89 AB CD EF 01 23 45 67 89 AB CD EF 01 23 45 67 89 AB CD EF "))
            // A short/garbage fingerprint must not be silently turned into a valid colonised one.
            Check.eq("ABC", PrivilegedAllowlist.colonise("abc"), "wrong length is left as-is (uppercased)")
        }

        Check.test("package names are JSON-escaped so a hostile name cannot break out") {
            val json = PrivilegedAllowlist.json(
                listOf(PrivilegedAllowlist.Browser("com.evil\"},\"type\":\"android\",\"info\":{\"package_name\":\"com.real", setOf(FP)))
            )!!
            // The injected quote must be escaped, so there is exactly one package_name key.
            val count = Regex("\"package_name\"").findAll(json).count()
            Check.eq(1, count, "no unescaped injection: $json")
            Check.truth(json.contains("com.evil\\\""), "quote is backslash-escaped")
        }

        Check.test("apk-key-hash origin is a deterministic b64url of the cert digest") {
            val a = PrivilegedAllowlist.apkKeyHashOrigin(byteArrayOf(1, 2, 3, 4))
            val b = PrivilegedAllowlist.apkKeyHashOrigin(byteArrayOf(1, 2, 3, 4))
            val c = PrivilegedAllowlist.apkKeyHashOrigin(byteArrayOf(1, 2, 3, 5))
            Check.eq(a, b, "deterministic")
            Check.truth(a != c, "different cert -> different origin")
            Check.truth(a.startsWith("android:apk-key-hash:"), "documented prefix")
            Check.truth(!a.contains("="), "b64url without padding")
            Check.truth(!a.contains("+") && !a.contains("/"), "url-safe alphabet")
        }
    }
}
