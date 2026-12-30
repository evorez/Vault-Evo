package `in`.evorez.vault.core.autofill

/** Minimal description of the unlock signal, used for logic tests. */
data class SessionSignal(val vaultId: String?, val expiresAt: Long, val now: Long) {
    val valid: Boolean get() = vaultId != null && expiresAt > now
}

/** A tiny helper so the autofill/exposure rules can be reasoned about and unit-tested. */
object AutofillPolicy {

    /**
     * Decides whether autofill may show datasets. All of these must hold:
     *  - the system says autofill is enabled for this service,
     *  - the app's session signal is valid (the vault is unlocked),
     *  - the vault's Keystore layer is hardware-backed, when the user opted
     *    into the strict setting.
     */
    fun canServe(
        autofillEnabledByUser: Boolean,
        sessionValid: Boolean,
        hardwareBacked: Boolean,
        requireHardwareBacked: Boolean
    ): Boolean = autofillEnabledByUser && sessionValid && (!requireHardwareBacked || hardwareBacked)

    /**
     * Decides whether a saved login may be offered to an autofill request.
     *
     * Either the requesting app's package name matches the login's stored
     * package, or the requesting web domain matches one of the login's URLs.
     * A blank request origin (e.g. a native app that does not expose its
     * package) never matches: autofill stays conservative.
     */
    fun matchesOrigin(
        loginUrls: List<String>,
        loginPackage: String?,
        loginTitle: String,
        requestDomain: String?,
        requestPackage: String?
    ): Boolean {
        if (requestPackage != null && loginPackage != null && requestPackage.equals(loginPackage, ignoreCase = true)) {
            return true
        }
        val domain = normaliseHost(requestDomain) ?: return false
        if (domain.isEmpty()) return false
        for (url in loginUrls) {
            val host = normaliseHost(url) ?: continue
            if (host == domain || host.endsWith("." + domain) || domain.endsWith("." + host)) return true
        }
        return false
    }

    /** Reduces a URL or bare host to its lower-case host name, without "www.". */
    fun normaliseHost(raw: String?): String? {
        if (raw == null) return null
        var s = raw.trim().lowercase()
        if (s.isEmpty()) return null
        s = s.removePrefix("https://").removePrefix("http://").removePrefix("androidapp://")
        val cut = s.indexOfAny(charArrayOf('/', '?', '#', ':'))
        if (cut >= 0) s = s.substring(0, cut)
        s = s.removePrefix("www.")
        return s.ifEmpty { null }
    }
}
