package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.gen.PasswordGenerator as G

object GeneratorTests {

    fun register() {

        Check.test("random passwords honour the requested length and classes") {
            val p = G.Policy(length = 24)
            repeat(25) {
                val out = G.generate(p)
                Check.eq(24, out.length)
                Check.truth(out.any { it in 'A'..'Z' }, "no upper in $out")
                Check.truth(out.any { it in 'a'..'z' }, "no lower in $out")
                Check.truth(out.any { it in '0'..'9' }, "no digit in $out")
                Check.truth(out.any { !it.isLetterOrDigit() }, "no symbol in $out")
            }
        }

        Check.test("every enabled class is present even at minimum length") {
            val p = G.Policy(length = 4)
            repeat(50) {
                val out = G.generate(p)
                Check.eq(4, out.length)
                Check.truth(out.any { it in 'A'..'Z' } && out.any { it in 'a'..'z' } &&
                    out.any { it in '0'..'9' } && out.any { !it.isLetterOrDigit() }, "classes missing in $out")
            }
        }

        Check.test("disabled classes never appear") {
            val p = G.Policy(length = 40, upper = false, symbols = false, requireEveryClass = false)
            repeat(10) {
                val out = G.generate(p)
                Check.truth(out.all { it in 'a'..'z' || it in '0'..'9' }, "unexpected char in $out")
            }
        }

        Check.test("excludeSimilar removes lookalike characters") {
            val p = G.Policy(length = 64, excludeSimilar = true, symbols = false)
            repeat(10) {
                val out = G.generate(p)
                for (bad in "Il1O0o") Check.truth(!out.contains(bad), "found $bad in $out")
            }
        }

        Check.test("excludeAmbiguous removes bracket-like characters") {
            val p = G.Policy(length = 64, excludeAmbiguous = true)
            repeat(10) {
                val out = G.generate(p)
                for (bad in "{}[]()") Check.truth(!out.contains(bad), "found $bad in $out")
            }
        }

        Check.test("two generated passwords differ") {
            val p = G.Policy(length = 20)
            val seen = HashSet<String>()
            repeat(50) { seen += G.generate(p) }
            Check.eq(50, seen.size)
        }

        Check.test("passphrases honour word count, separator and capitalisation") {
            val p = G.Policy(
                kind = G.Kind.PASSPHRASE, wordCount = 5, wordSeparator = ".",
                capitalizeWords = true, includeNumberInPassphrase = true
            )
            val out = G.generate(p)
            val parts = out.split(".")
            Check.eq(6, parts.size) // 5 words + the 2-digit tail
            for (i in 0 until 5) {
                Check.truth(parts[i].isNotEmpty() && parts[i].first().isUpperCase(), "word $i not capitalised: $out")
            }
            Check.truth(parts[5].all { it.isDigit() } && parts[5].length == 2, "tail not 2 digits: ${parts[5]}")
        }

        Check.test("passphrases do not repeat a word inside one phrase") {
            val p = G.Policy(kind = G.Kind.PASSPHRASE, wordCount = 8, wordSeparator = "-", includeNumberInPassphrase = false)
            repeat(20) {
                val words = G.generate(p).split("-")
                Check.eq(8, words.size)
                Check.eq(8, words.toSet().size)
            }
        }

        Check.test("PINs are digits only and avoid trivial runs") {
            val p = G.Policy(kind = G.Kind.PIN, length = 6)
            var runs = 0
            var ascending = 0
            repeat(200) {
                val out = G.generate(p)
                Check.eq(6, out.length)
                Check.truth(out.all { it.isDigit() }, "non-digit in $out")
                for (i in 1 until out.length) if (out[i] == out[i - 1]) runs++
                for (i in 2 until out.length) {
                    if (out[i - 2] + 1 == out[i - 1] && out[i - 1] + 1 == out[i]) ascending++
                }
            }
            Check.eq(0, runs, "adjacent duplicate digits must never be generated")
            Check.eq(0, ascending, "ascending digit runs must never be generated")
        }

        Check.test("usernames stay within the requested length") {
            val p = G.Policy(kind = G.Kind.USERNAME, length = 12, wordSeparator = ".")
            repeat(20) {
                val out = G.generate(p)
                Check.truth(out.length in 4..12, "bad length ${out.length}: $out")
                Check.truth(out.all { it.isLetterOrDigit() || it == '.' }, "unexpected char in $out")
            }
        }

        Check.test("invalid policies are rejected with a reason") {
            Check.truth(G.Policy(length = 3).validate() != null)
            Check.truth(G.Policy(length = 500).validate() != null)
            Check.truth(G.Policy(upper = false, lower = false, digits = false, symbols = false).validate() != null)
            Check.truth(G.Policy(kind = G.Kind.PASSPHRASE, wordCount = 2).validate() != null)
            Check.truth(G.Policy(kind = G.Kind.PIN, length = 3).validate() != null)
            Check.truth(G.Policy(length = 20).validate() == null)
            Check.truth(Check.fails { G.generate(G.Policy(length = 3)) } != null)
        }

        Check.test("entropy grows with length and character classes") {
            val bits20 = G.entropyBits(G.Policy(length = 20))
            val bits40 = G.entropyBits(G.Policy(length = 40))
            Check.truth(bits40 > bits20 * 1.9, "entropy should roughly double with length")
            val limited = G.entropyBits(G.Policy(length = 20, upper = false, digits = false, symbols = false))
            Check.truth(bits20 > limited)
            Check.truth(G.entropyBits(G.Policy(length = 20)) > 100, "20 chars should exceed 100 bits")
        }

        Check.test("passphrase entropy reflects the word list and count") {
            val e5 = G.entropyBits(G.Policy(kind = G.Kind.PASSPHRASE, wordCount = 5, includeNumberInPassphrase = false))
            val e8 = G.entropyBits(G.Policy(kind = G.Kind.PASSPHRASE, wordCount = 8, includeNumberInPassphrase = false))
            Check.truth(e5 > 30, "5 words should exceed 30 bits, got $e5")
            Check.truth(e8 > e5)
        }

        Check.test("strength labels cover the documented bands") {
            Check.eq("Very weak", G.strengthLabel(10.0))
            Check.eq("Weak", G.strengthLabel(30.0))
            Check.eq("Fair", G.strengthLabel(45.0))
            Check.eq("Strong", G.strengthLabel(70.0))
            Check.eq("Very strong", G.strengthLabel(95.0))
        }

        Check.test("estimateEntropy penalises repetition and class poverty") {
            val strong = G.estimateEntropy("k9#Lp2!xQz7@Vm4\$")
            val weak = G.estimateEntropy("aaaaaaaa")
            val poor = G.estimateEntropy("abcdefgh")
            Check.truth(strong > 80, "expected strong, got $strong")
            Check.truth(weak < 20, "expected weak, got $weak")
            Check.truth(poor < 45, "an 8-character lower-case password is not strong: $poor")
            Check.truth(G.estimateEntropy("") == 0.0)
        }
    }
}
