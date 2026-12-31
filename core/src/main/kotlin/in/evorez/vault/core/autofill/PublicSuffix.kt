package `in`.evorez.vault.core.autofill

/**
 * Public Suffix List (PSL) resolver.
 *
 * Credential matching must compare *registrable domains*, not raw suffixes:
 * without a PSL, `evil.co.uk` and `bank.co.uk` look like they share a
 * registrable domain, and `foo.github.io` and `bar.github.io` look like
 * sub-domains of one owner when they are not.  This object implements the PSL
 * algorithm (https://publicsuffix.org/list/) directly over the list bundled at
 * `core/src/main/resources/public_suffix_list.dat`:
 *
 *   1. canonicalise the host (lower-case; non-ASCII labels via IDN/punycode;
 *      invalid names are rejected rather than guessed),
 *   2. the prevailing rule is an exception rule (`!x.y`) if one matches,
 *      otherwise the longest matching exact or wildcard (`*.y`) rule — an
 *      unmatched host falls back to the implicit `*` rule,
 *   3. the public suffix is the labels matched by the prevailing rule; the
 *      registrable domain is that suffix plus one more label (`example.co.uk`).
 *
 * The list is loaded once and the resolver **fails closed**: if the resource is
 * missing, [publicSuffix] and [registrableDomain] return null instead of
 * guessing, and the autofill policy treats that as "cannot match".
 *
 * Licence/provenance: the PSL is distributed under the Mozilla Public License
 * 2.0; the file is unmodified and its origin is recorded in docs/LICENSES.md.
 */
object PublicSuffix {

    private class RuleSet(
        val exact: Set<String>,
        val wildcard: Set<String>,
        val exception: Set<String>,
        val loaded: Boolean
    )

    private val rules: RuleSet by lazy { load() }

    private fun load(): RuleSet {
        val exact = HashSet<String>()
        val wildcard = HashSet<String>()
        val exception = HashSet<String>()
        val stream = runCatching {
            PublicSuffix::class.java.classLoader?.getResourceAsStream("public_suffix_list.dat")
        }.getOrNull() ?: return RuleSet(exact, wildcard, exception, false)
        stream.use { input ->
            input.bufferedReader(Charsets.UTF_8).forEachLine { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("//")) return@forEachLine
                val rule = line.substringBefore(" //").trim()
                if (rule.isEmpty()) return@forEachLine
                when {
                    rule.startsWith("!") -> exception += asciiRule(rule.substring(1)) ?: return@forEachLine
                    rule.startsWith("*.") -> wildcard += asciiRule(rule.substring(2)) ?: return@forEachLine
                    else -> exact += asciiRule(rule) ?: return@forEachLine
                }
            }
        }
        return RuleSet(exact, wildcard, exception, exact.isNotEmpty() || wildcard.isNotEmpty())
    }

    /** Non-ASCII rules (IDN section) are converted to their ASCII/punycode form. */
    private fun asciiRule(rule: String): String? {
        val lower = rule.lowercase()
        if (lower.all { it.code <= 127 }) return lower
        return runCatching { java.net.IDN.toASCII(lower).lowercase() }.getOrNull()
    }

    /** True when the bundled PSL was found and parsed. */
    fun isAvailable(): Boolean = rules.loaded

    /** Number of rules loaded (diagnostics and tests). */
    fun ruleCount(): Int = rules.exact.size + rules.wildcard.size + rules.exception.size

    /**
     * Canonicalises a host, URL or `androidapp://` origin to a bare lower-case
     * host name.  Returns null for anything that is not a plausible hostname.
     */
    fun canonicalHost(input: String?): String? {
        if (input == null) return null
        var h = input.trim().lowercase()
        if (h.isEmpty()) return null
        if (h.startsWith("https://") || h.startsWith("http://") || h.startsWith("androidapp://")) {
            h = h.substringAfter("://")
        }
        // Drop userinfo, path, query, fragment and port.
        val cut = h.indexOfAny(charArrayOf('/', '?', '#', ':', '@'))
        if (cut >= 0) h = h.substring(0, cut)
        if (h.endsWith(".")) h = h.dropLast(1)
        if (h.isEmpty() || h.length > 253) return null
        if (h.any { it.isWhitespace() }) return null
        if (h.any { it.code > 127 }) {
            h = runCatching { java.net.IDN.toASCII(h).lowercase() }.getOrNull() ?: return null
        }
        for (label in h.split('.')) {
            if (label.isEmpty() || label.length > 63) return null
            if (label.startsWith('-') || label.endsWith('-')) return null
            if (label.any { !(it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_') }) return null
        }
        return h
    }

    /** True for IPv4/IPv6 literals (which have no registrable domain). */
    fun isIpLiteral(host: String): Boolean {
        if (host.startsWith("[") || host.contains(':')) return true
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } && (p.toIntOrNull() ?: 256) in 0..255 }
    }

    /**
     * Returns the public suffix for [host] (e.g. "co.uk", "github.io", "com")
     * or null when no registrable answer exists.  Exception rules win; then
     * the longest exact or wildcard rule; then the implicit `*` rule.
     */
    fun publicSuffix(host: String?): String? {
        val h = canonicalHost(host) ?: return null
        if (isIpLiteral(h)) return null
        if (!rules.loaded) return null
        val labels = h.split('.')
        if (labels.size < 2) return null // a single label ("localhost") has no public suffix

        // 1. Exception rules win outright (e.g. "!www.ck" -> public suffix "ck").
        for (i in labels.indices) {
            val suffix = labels.subList(i, labels.size).joinToString(".")
            if (suffix in rules.exception) return labels.subList(i + 1, labels.size).joinToString(".")
        }

        // 2. Longest matching exact or wildcard rule.  A wildcard "*.X" matches
        //    any single-label prefix of X, i.e. the suffix "label.X".
        var bestLabels = 0
        for (i in labels.indices) {
            val suffix = labels.subList(i, labels.size).joinToString(".")
            val count = labels.size - i
            if (suffix in rules.exact) bestLabels = maxOf(bestLabels, count)
            if (i < labels.size - 1) {
                val parent = labels.subList(i + 1, labels.size).joinToString(".")
                if (parent in rules.wildcard) bestLabels = maxOf(bestLabels, count)
            }
        }
        if (bestLabels == 0) return labels.last() // implicit "*" rule

        // 3. Public suffix = the rightmost [bestLabels] labels.
        return labels.subList(labels.size - bestLabels, labels.size).joinToString(".")
    }

    /**
     * The registrable domain ("eTLD+1") for [host], or null when the host has
     * none: IP literals, single labels, invalid names, public suffixes
     * themselves, or a missing PSL.
     */
    fun registrableDomain(host: String?): String? {
        val h = canonicalHost(host) ?: return null
        if (isIpLiteral(h)) return null
        val suffix = publicSuffix(h) ?: return null
        if (h == suffix) return null // the host *is* a public suffix
        val labels = h.split('.')
        val suffixLabels = suffix.split('.').size
        if (labels.size <= suffixLabels) return null
        return labels.subList(labels.size - suffixLabels - 1, labels.size).joinToString(".")
    }
}
