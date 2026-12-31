package `in`.evorez.vault.core.autofill

import `in`.evorez.vault.core.json.Json
import `in`.evorez.vault.core.json.int
import `in`.evorez.vault.core.json.list
import `in`.evorez.vault.core.json.obj
import `in`.evorez.vault.core.json.str

/**
 * Digital Asset Links (DAL) statement evaluation.
 *
 * A website declares which Android apps are its legitimate clients in
 * `https://<domain>/.well-known/assetlinks.json`.  Android's own
 * `AutofillService` documentation requires a service to use this association
 * (together with the system's domain verification) before filling a webpage
 * request from an app that is not a known browser.
 *
 * This object is the **pure** half of that check: it parses a statement set and
 * answers "does this statement list bind `packageName` with certificate
 * `fingerprint` to this relation?".  Fetching the file requires the network,
 * which this app deliberately does not have; on a device the operating system
 * performs the fetch and verification and reports the result through
 * `DomainVerificationManager` — the Android layer feeds that answer in as
 * `RequestContext.domainVerifiedForPackage`.  Keeping the evaluator here means
 * the rules (format, fingerprint normalisation, relation filtering, multiple
 * certificates, `*` wildcard) are directly host-testable.
 */
object DigitalAssetLinks {

    const val RELATION_HANDLE_ALL_URLS = "handle_all_urls"
    const val RELATION_COMMON_HANDLE_ALL_URLS = "delegate_permission/common.handle_all_urls"
    const val NAMESPACE_ANDROID_APP = "android_app"

    /** One `android_app` target from a statement's `target` object. */
    data class AndroidTarget(
        val namespace: String?,
        val packageName: String?,
        val sha256CertFingerprints: List<String>
    )

    data class Statement(
        val relation: List<String>,
        val targets: List<AndroidTarget>
    )

    /**
     * Parses a `assetlinks.json` document.  Returns an empty list for anything
     * that is not a JSON array of statements — a malformed file must never
     * accidentally verify.
     */
    fun parseStatements(jsonText: String): List<Statement> {
        val root = runCatching { Json.parse(jsonText) }.getOrNull() as? List<Any?> ?: return emptyList()
        val out = ArrayList<Statement>()
        for (raw in root) {
            val obj = raw as? Map<String, Any?> ?: continue
            val relation = (obj.list("relation") ?: emptyList()).mapNotNull { it as? String }
            val targetObj = obj.obj("target") ?: continue
            val namespace = targetObj.str("namespace")
            val pkg = targetObj.str("package_name")
            val prints = (targetObj.list("sha256_cert_fingerprints") ?: emptyList()).mapNotNull { it as? String }
            out += Statement(
                relation = relation,
                targets = listOf(AndroidTarget(namespace, pkg, prints))
            )
        }
        return out
    }

    /** Normalises a certificate fingerprint: lower-case, no colons or spaces. */
    fun normaliseFingerprint(raw: String): String =
        raw.trim().lowercase().replace(":", "").replace(" ", "")

    /**
     * True when [jsonText] contains a statement that (a) carries the web
     * handle-all-urls relation and (b) names an `android_app` target for
     * [packageName] with one of [certificateFingerprints].
     *
     * Every condition is mandatory: an unknown namespace, a statement without
     * the relation, or a fingerprint mismatch all fail closed.
     */
    fun verifies(jsonText: String, packageName: String, certificateFingerprints: List<String>): Boolean {
        if (packageName.isBlank()) return false
        val wanted = certificateFingerprints.map { normaliseFingerprint(it) }.filter { it.isNotEmpty() }.toSet()
        if (wanted.isEmpty()) return false
        for (statement in parseStatements(jsonText)) {
            val hasRelation = statement.relation.any {
                it == RELATION_COMMON_HANDLE_ALL_URLS || it == RELATION_HANDLE_ALL_URLS
            }
            if (!hasRelation) continue
            for (target in statement.targets) {
                if (target.namespace != NAMESPACE_ANDROID_APP) continue
                if (target.packageName != packageName) continue
                val listed = target.sha256CertFingerprints.map { normaliseFingerprint(it) }.filter { it.isNotEmpty() }.toSet()
                if (listed.any { it in wanted }) return true
            }
        }
        return false
    }

    /**
     * A browser allowlist entry: the user (or a curated default) explicitly
     * trusts a browser package only when its signing certificate matches.
     */
    data class TrustedBrowser(val packageName: String, val certificateSha256: Set<String>)

    fun isTrustedBrowser(
        allowlist: List<TrustedBrowser>,
        packageName: String?,
        certificateFingerprints: List<String>
    ): Boolean {
        if (packageName.isNullOrBlank()) return false
        val current = certificateFingerprints.map { normaliseFingerprint(it) }.filter { it.isNotEmpty() }.toSet()
        if (current.isEmpty()) return false
        return allowlist.any { entry ->
            entry.packageName.equals(packageName, ignoreCase = true) &&
                entry.certificateSha256.map { normaliseFingerprint(it) }.toSet() == current
        }
    }
}
