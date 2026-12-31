package `in`.evorez.vault.app.autofill

import android.content.Context
import `in`.evorez.vault.core.autofill.DigitalAssetLinks
import `in`.evorez.vault.core.json.Json
import `in`.evorez.vault.core.json.list
import `in`.evorez.vault.core.json.str

/**
 * Browsers the user has explicitly trusted for autofill, pinned to the signing
 * certificate fingerprints observed when they were added.
 *
 * The system's `ROLE_BROWSER` holder is trusted automatically (the OS itself
 * decided which app is the default browser).  This list is the manual escape
 * hatch for users who want autofill inside a second browser, or on devices
 * where the role API is unavailable — and unlike a bare package name it cannot
 * be spoofed by a sideloaded app with the same package name, because the
 * certificate fingerprint must still match.
 */
object TrustedBrowsers {

    private const val PREFS = "evorez.autofill"
    private const val KEY_BROWSERS = "trusted_browsers_json"

    fun list(context: Context): List<DigitalAssetLinks.TrustedBrowser> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_BROWSERS, null) ?: return emptyList()
        val parsed = runCatching { Json.parse(raw) as? List<Any?> }.getOrNull() ?: return emptyList()
        return parsed.mapNotNull { entry ->
            val obj = entry as? Map<String, Any?> ?: return@mapNotNull null
            val pkg = obj.str("packageName")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val certs = (obj.list("certificateSha256") ?: emptyList()).mapNotNull { it as? String }.toSet()
            if (certs.isEmpty()) return@mapNotNull null
            DigitalAssetLinks.TrustedBrowser(pkg, certs)
        }
    }

    fun add(context: Context, packageName: String, certificateSha256: List<String>) {
        val current = list(context).filterNot { it.packageName.equals(packageName, ignoreCase = true) }
        val next = current + DigitalAssetLinks.TrustedBrowser(
            packageName,
            certificateSha256.map { DigitalAssetLinks.normaliseFingerprint(it) }.filter { it.isNotEmpty() }.toSet()
        )
        save(context, next)
    }

    fun remove(context: Context, packageName: String) {
        save(context, list(context).filterNot { it.packageName.equals(packageName, ignoreCase = true) })
    }

    private fun save(context: Context, entries: List<DigitalAssetLinks.TrustedBrowser>) {
        val json = Json.write(entries.map {
            linkedMapOf(
                "packageName" to it.packageName,
                "certificateSha256" to it.certificateSha256.sorted()
            )
        })
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_BROWSERS, json).commit()
    }
}
