package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.autofill.DigitalAssetLinks

/**
 * Digital Asset Links evaluation. Synthetic fingerprints only; nothing here
 * contacts the network (the on-device check is performed by the OS and its
 * result is fed into the policy as a fact).
 */
object DigitalAssetLinksTests {

    private const val CERT = "aa11bb22cc33dd44ee55ff660011223344556677889900aabbccddeeff00112233"
    private const val OTHER = "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100"

    private fun statement(
        relation: String = DigitalAssetLinks.RELATION_COMMON_HANDLE_ALL_URLS,
        namespace: String = "android_app",
        pkg: String = "com.example.app",
        certs: List<String> = listOf(CERT)
    ): String {
        val certJson = certs.joinToString(",") { "\"$it\"" }
        return """[{"relation":["$relation"],"target":{"namespace":"$namespace","package_name":"$pkg","sha256_cert_fingerprints":[$certJson]}}]"""
    }

    fun register() {

        Check.test("DAL verifies a well-formed statement with a matching fingerprint") {
            Check.truth(DigitalAssetLinks.verifies(statement(), "com.example.app", listOf(CERT)))
        }

        Check.test("DAL accepts colon-separated, upper-case fingerprints") {
            val colon = CERT.uppercase().chunked(2).joinToString(":")
            Check.truth(DigitalAssetLinks.verifies(statement(certs = listOf(colon)), "com.example.app", listOf(CERT)))
            Check.truth(DigitalAssetLinks.verifies(statement(), "com.example.app", listOf(colon)))
        }

        Check.test("DAL rejects a different certificate, package, namespace or relation") {
            Check.truth(!DigitalAssetLinks.verifies(statement(certs = listOf(OTHER)), "com.example.app", listOf(CERT)), "wrong cert")
            Check.truth(!DigitalAssetLinks.verifies(statement(pkg = "com.other.app"), "com.example.app", listOf(CERT)), "wrong package")
            Check.truth(!DigitalAssetLinks.verifies(statement(namespace = "web"), "com.example.app", listOf(CERT)), "wrong namespace")
            Check.truth(!DigitalAssetLinks.verifies(statement(relation = "delegate_permission/common.query_webapk"), "com.example.app", listOf(CERT)), "wrong relation")
        }

        Check.test("DAL accepts the short handle_all_urls relation and multiple listed certificates") {
            Check.truth(DigitalAssetLinks.verifies(statement(relation = DigitalAssetLinks.RELATION_HANDLE_ALL_URLS), "com.example.app", listOf(CERT)))
            Check.truth(DigitalAssetLinks.verifies(statement(certs = listOf(OTHER, CERT)), "com.example.app", listOf(CERT)))
        }

        Check.test("DAL fails closed on malformed, empty or hostile documents") {
            Check.truth(!DigitalAssetLinks.verifies("", "com.example.app", listOf(CERT)))
            Check.truth(!DigitalAssetLinks.verifies("not json", "com.example.app", listOf(CERT)))
            Check.truth(!DigitalAssetLinks.verifies("{}", "com.example.app", listOf(CERT)))
            Check.truth(!DigitalAssetLinks.verifies("[]", "com.example.app", listOf(CERT)))
            Check.truth(!DigitalAssetLinks.verifies(statement(), "", listOf(CERT)), "no package")
            Check.truth(!DigitalAssetLinks.verifies(statement(), "com.example.app", emptyList()), "no fingerprints")
            Check.truth(!DigitalAssetLinks.verifies(statement(certs = emptyList()), "com.example.app", listOf(CERT)), "statement lists no certs")
            Check.truth(!DigitalAssetLinks.verifies("""[{"relation":["delegate_permission/common.handle_all_urls"]}]""", "com.example.app", listOf(CERT)), "no target")
        }

        Check.test("DAL parser ignores non-object entries and normalises fingerprints") {
            val parsed = DigitalAssetLinks.parseStatements("""[1, "x", null, ${statement().removeSurrounding("[", "]")}]""")
            Check.eq(1, parsed.size)
            Check.eq("com.example.app", parsed[0].targets[0].packageName)
            Check.eq(CERT, DigitalAssetLinks.normaliseFingerprint("AA:11:BB:22:CC:33:DD:44:EE:55:FF:66:00:11:22:33:44:55:66:77:88:99:00:AA:BB:CC:DD:EE:FF:00:11:22:33"))
        }

        Check.test("trusted-browser allowlist requires an exact package and certificate-set match") {
            val allow = listOf(DigitalAssetLinks.TrustedBrowser("com.example.browser", setOf(CERT)))
            Check.truth(DigitalAssetLinks.isTrustedBrowser(allow, "com.example.browser", listOf(CERT)))
            Check.truth(!DigitalAssetLinks.isTrustedBrowser(allow, "com.example.browser", listOf(OTHER)), "wrong cert")
            Check.truth(!DigitalAssetLinks.isTrustedBrowser(allow, "com.evil.browser", listOf(CERT)), "spoofed package")
            Check.truth(!DigitalAssetLinks.isTrustedBrowser(allow, "com.example.browser", listOf(CERT, OTHER)), "extra cert changes identity")
            Check.truth(!DigitalAssetLinks.isTrustedBrowser(allow, null, listOf(CERT)), "no package")
            Check.truth(!DigitalAssetLinks.isTrustedBrowser(allow, "com.example.browser", emptyList()), "no certs")
        }
    }
}
