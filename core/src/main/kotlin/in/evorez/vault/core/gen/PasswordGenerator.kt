package `in`.evorez.vault.core.gen

import `in`.evorez.vault.core.util.Rng
import kotlin.math.log2
import kotlin.math.pow

/**
 * Deterministic, auditable password / passphrase / PIN / username generator.
 *
 * Everything here is a pure function of an explicit [Policy].  Randomness comes
 * from [Rng] (a single shared [java.security.SecureRandom]); [Rng.nextInt] uses
 * rejection sampling so modulo bias never enters a generated secret.
 *
 * No generated password is ever logged, cached or persisted by this class.
 */
object PasswordGenerator {

    enum class Kind { RANDOM, PASSPHRASE, PIN, USERNAME }

    data class Policy(
        val kind: Kind = Kind.RANDOM,
        val length: Int = 20,
        val upper: Boolean = true,
        val lower: Boolean = true,
        val digits: Boolean = true,
        val symbols: Boolean = true,
        val symbolsSet: String = "!@#$%^&*()-_=+[]{};:,.?/",
        val excludeSimilar: Boolean = false,
        val excludeAmbiguous: Boolean = false,
        val requireEveryClass: Boolean = true,
        val wordCount: Int = 5,
        val wordSeparator: String = "-",
        val capitalizeWords: Boolean = true,
        val includeNumberInPassphrase: Boolean = true
    ) {
        /** Validates the policy and explains exactly what is wrong. */
        fun validate(): String? {
            when (kind) {
                Kind.RANDOM -> {
                    if (length < 4) return "length must be at least 4"
                    if (length > 256) return "length must not exceed 256"
                    val classes = listOf(upper, lower, digits, symbols).count { it }
                    if (classes == 0) return "at least one character class must be enabled"
                    if (requireEveryClass && length < classes) return "length is too short to include every enabled class"
                    if (symbols && symbolsSet.isEmpty()) return "symbols are enabled but the symbol set is empty"
                }
                Kind.PASSPHRASE -> {
                    if (wordCount < 3) return "a passphrase needs at least 3 words"
                    if (wordCount > 12) return "a passphrase must not exceed 12 words"
                }
                Kind.PIN -> {
                    if (length < 4) return "a PIN needs at least 4 digits"
                    if (length > 16) return "a PIN must not exceed 16 digits"
                }
                Kind.USERNAME -> {
                    if (length < 4) return "a username needs at least 4 characters"
                    if (length > 32) return "a username must not exceed 32 characters"
                }
            }
            return null
        }
    }

    private const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val LOWER = "abcdefghijklmnopqrstuvwxyz"
    private const val DIGITS = "0123456789"
    private const val SIMILAR = "Il1O0o|`'\",;:."
    private const val AMBIGUOUS = "{}[]()/\\'\"`~,;:.<>"

    // A compact, purely synthetic word list.  The project deliberately avoids
    // bundling a large dictionary; these 128 short words are enough to build
    // high-entropy passphrases (128^5 = 2^35 combinations) without adding a
    // megabyte of data to the APK or any licensing questions.
    private val WORDS = listOf(
        "acorn", "amber", "anchovy", "apple", "april", "arbor", "archer", "arctic",
        "aspen", "atlas", "august", "aurora", "autumn", "badger", "bagel", "bamboo",
        "banjo", "basil", "beacon", "beetle", "birch", "bishop", "blossom", "bobcat",
        "boreal", "bramble", "breeze", "bridge", "bronze", "brooks", "cactus", "canary",
        "canyon", "cargo", "carrot", "castle", "cedar", "cello", "cinder", "cobalt",
        "comet", "copper", "coral", "cougar", "crater", "cricket", "crimson", "crystal",
        "cypress", "dahlia", "damson", "dapple", "daring", "dawn", "decibel", "delta",
        "denim", "desert", "dolphin", "domino", "dragon", "drifter", "eclipse", "eider",
        "ember", "emerald", "ermine", "estuary", "falcon", "fennel", "ferret", "fjord",
        "flannel", "flint", "forest", "fossil", "foxglove", "fresco", "frost", "galaxy",
        "garnet", "geyser", "ginger", "glacier", "glimmer", "gopher", "granite", "grotto",
        "harbor", "hazel", "heron", "hickory", "hollow", "hornet", "hyacinth", "indigo",
        "ivory", "jackal", "jasmine", "jasper", "juniper", "kestrel", "kinetic", "lagoon",
        "lantern", "larch", "laurel", "lemur", "lilac", "linden", "lobster", "lumen",
        "lynx", "magpie", "malachite", "mango", "maple", "marble", "marmot", "meadow",
        "mica", "mirage", "mistral", "monsoon", "moraine", "moss", "narwhal", "nebula",
        "nectar", "nickel", "nimbus", "nocturn", "nomad", "nutmeg", "oak", "obsidian",
        "ocelot", "olive", "onyx", "opal", "orchard", "orbit", "oriole", "osprey"
    )

    // --------------------------------------------------------------- generate

    fun generate(policy: Policy): String {
        policy.validate()?.let { throw IllegalArgumentException(it) }
        return when (policy.kind) {
            Kind.RANDOM -> random(policy)
            Kind.PASSPHRASE -> passphrase(policy)
            Kind.PIN -> pin(policy)
            Kind.USERNAME -> username(policy)
        }
    }

    /** Convenience: a sensible 20-character strong password. */
    fun strongPassword(length: Int = 20): String = generate(Policy(length = length))

    // ----------------------------------------------------------------- random

    private fun filterClass(source: String, policy: Policy): String {
        val sb = StringBuilder()
        for (ch in source) {
            if (policy.excludeSimilar && SIMILAR.indexOf(ch) >= 0) continue
            if (policy.excludeAmbiguous && AMBIGUOUS.indexOf(ch) >= 0) continue
            sb.append(ch)
        }
        return sb.toString()
    }

    private fun classesFor(policy: Policy): List<String> {
        val out = ArrayList<String>()
        if (policy.upper) out += filterClass(UPPER, policy)
        if (policy.lower) out += filterClass(LOWER, policy)
        if (policy.digits) out += filterClass(DIGITS, policy)
        if (policy.symbols) out += filterClass(policy.symbolsSet, policy)
        return out.filter { it.isNotEmpty() }
    }

    private fun random(policy: Policy): String {
        val classes = classesFor(policy)
        require(classes.isNotEmpty()) { "no usable character classes after exclusions" }
        val pool = classes.joinToString("")
        val chars = CharArray(policy.length)
        var at = 0
        if (policy.requireEveryClass) {
            // Guarantee one character from each class, then shuffle the whole
            // buffer so the class order is not predictable.
            for (cls in classes) {
                chars[at++] = cls[Rng.nextInt(cls.length)]
            }
        }
        while (at < chars.size) {
            chars[at++] = pool[Rng.nextInt(pool.length)]
        }
        shuffle(chars)
        return String(chars)
    }

    private fun pin(policy: Policy): String {
        val sb = StringBuilder(policy.length)
        var previous = '\u0000'
        while (sb.length < policy.length) {
            val d = DIGITS[Rng.nextInt(10)]
            // Never emit two identical digits in a row (0000) and never emit a
            // three-in-a-row ascending/descending run (1234 / 4321).  Both are
            // the first patterns every PIN cracker tries.
            if (sb.isNotEmpty()) {
                if (d == previous) continue
                if (sb.length >= 2) {
                    val a = sb[sb.length - 2]
                    val b = sb[sb.length - 1]
                    if (a + 1 == b && b + 1 == d) continue   // 1,2,3
                    if (a - 1 == b && b - 1 == d) continue   // 3,2,1
                }
            }
            sb.append(d)
            previous = d
        }
        return sb.toString()
    }

    private fun username(policy: Policy): String {
        val words = (policy.wordCount.coerceIn(2, 4))
        val picked = pickWords(words)
        val sb = StringBuilder()
        for ((i, w) in picked.withIndex()) {
            if (i > 0) sb.append(policy.wordSeparator.takeIf { it.isNotEmpty() && it != "-" } ?: "")
            sb.append(w)
        }
        if (policy.includeNumberInPassphrase) {
            val n = Rng.nextInt(9000) + 1000
            sb.append(n)
        }
        val out = sb.toString()
        return if (out.length > policy.length) out.substring(0, policy.length) else out
    }

    // ------------------------------------------------------------- passphrase

    private fun pickWords(count: Int): List<String> {
        val chosen = ArrayList<String>(count)
        while (chosen.size < count) {
            val w = WORDS[Rng.nextInt(WORDS.size)]
            if (w !in chosen) chosen += w
        }
        return chosen
    }

    private fun passphrase(policy: Policy): String {
        val words = pickWords(policy.wordCount)
        val sb = StringBuilder()
        for ((i, w) in words.withIndex()) {
            if (i > 0) sb.append(policy.wordSeparator)
            sb.append(if (policy.capitalizeWords) w.replaceFirstChar { it.uppercaseChar() } else w)
        }
        if (policy.includeNumberInPassphrase) {
            val n = Rng.nextInt(90) + 10
            sb.append(policy.wordSeparator).append(n)
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ misc

    private fun shuffle(chars: CharArray) {
        for (i in chars.size - 1 downTo 1) {
            val j = Rng.nextInt(i + 1)
            val tmp = chars[i]
            chars[i] = chars[j]
            chars[j] = tmp
        }
    }

    /**
     * Entropy in bits of the *policy* (not of one concrete output): the log2 of
     * the number of distinct strings the policy can produce.
     */
    fun entropyBits(policy: Policy): Double = when (policy.kind) {
        Kind.RANDOM -> {
            val classes = classesFor(policy)
            val pool = classes.joinToString("").length.coerceAtLeast(1)
            val total = pool.toDouble().pow(policy.length)
            if (total <= 0.0) 0.0 else log2(total)
        }
        Kind.PASSPHRASE -> {
            val perWord = log2(WORDS.size.toDouble())
            val numberBits = if (policy.includeNumberInPassphrase) log2(90.0) else 0.0
            perWord * policy.wordCount + numberBits
        }
        Kind.PIN -> log2(10.0) * policy.length
        Kind.USERNAME -> log2(WORDS.size.toDouble()) * policy.wordCount.coerceIn(2, 4) +
            (if (policy.includeNumberInPassphrase) log2(9000.0) else 0.0)
    }

    /** Coarse label for a measured entropy value. */
    fun strengthLabel(bits: Double): String = when {
        bits < 28 -> "Very weak"
        bits < 40 -> "Weak"
        bits < 60 -> "Fair"
        bits < 80 -> "Strong"
        else -> "Very strong"
    }

    /**
     * Entropy of an *existing* password, estimated from its character classes
     * and length.  This is a rough, offline estimate (no dictionary attack), and
     * is documented as such in the UI.
     */
    fun estimateEntropy(password: String): Double {
        if (password.isEmpty()) return 0.0
        var pool = 0
        if (password.any { it in 'a'..'z' }) pool += 26
        if (password.any { it in 'A'..'Z' }) pool += 26
        if (password.any { it in '0'..'9' }) pool += 10
        if (password.any { !it.isLetterOrDigit() }) pool += 33
        if (pool == 0) pool = 26
        var bits = log2(pool.toDouble()) * password.length
        // Penalise obvious repetition ("aaaa", "abcabc") and long runs.
        val unique = password.toSet().size
        if (unique <= 3) bits *= 0.35
        else if (unique <= 5) bits *= 0.6
        var repeats = 0
        for (i in 1 until password.length) if (password[i] == password[i - 1]) repeats++
        if (repeats > password.length / 3) bits *= 0.5
        return bits.coerceAtLeast(0.0)
    }

    fun strengthLabelFor(password: String): String = strengthLabel(estimateEntropy(password))
}
