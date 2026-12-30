package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.auth.Otp
import `in`.evorez.vault.core.model.TotpAlgorithm

/**
 * Authenticator verification against the published RFC vectors.
 *
 *  - HOTP: RFC 4226 appendix D
 *  - TOTP: RFC 6238 appendix B (SHA-1, SHA-256, SHA-512)
 */
object OtpTests {

    private fun seed(len: Int): ByteArray = "1234567890".repeat(len / 10 + 1).substring(0, len).toByteArray()

    fun register() {

        // ------------------------------------------------------ RFC 4226 HOTP
        Check.test("HOTP matches RFC 4226 appendix D (counters 0-9)") {
            val expected = listOf(
                "755224", "287082", "359152", "969429", "338314",
                "254676", "287922", "162583", "399871", "520489"
            )
            val secret = seed(20)
            for (counter in 0 until 10) {
                val code = Otp.hotp(secret, counter.toLong(), 6, TotpAlgorithm.SHA1)
                Check.eq(expected[counter], code, "counter $counter")
            }
        }

        // ------------------------------------------- RFC 6238 TOTP (8 digits)
        val timestamps = longArrayOf(59L, 1111111109L, 1111111111L, 1234567890L, 2000000000L, 20000000000L)

        val sha1 = arrayOf("94287082", "07081804", "14050471", "89005924", "69279037", "65353130")
        val sha256 = arrayOf("46119246", "68084774", "67062674", "91819424", "90698825", "77737706")
        val sha512 = arrayOf("90693936", "25091201", "99943326", "93441116", "38618901", "47863826")

        Check.test("TOTP-HMAC-SHA1 matches RFC 6238 appendix B") {
            for (i in timestamps.indices) {
                Check.eq(
                    sha1[i],
                    Otp.totp(seed(20), timestamps[i], 30, 8, TotpAlgorithm.SHA1),
                    "t=${timestamps[i]}"
                )
            }
        }

        Check.test("TOTP-HMAC-SHA256 matches RFC 6238 appendix B") {
            for (i in timestamps.indices) {
                Check.eq(
                    sha256[i],
                    Otp.totp(seed(32), timestamps[i], 30, 8, TotpAlgorithm.SHA256),
                    "t=${timestamps[i]}"
                )
            }
        }

        Check.test("TOTP-HMAC-SHA512 matches RFC 6238 appendix B") {
            for (i in timestamps.indices) {
                Check.eq(
                    sha512[i],
                    Otp.totp(seed(64), timestamps[i], 30, 8, TotpAlgorithm.SHA512),
                    "t=${timestamps[i]}"
                )
            }
        }

        Check.test("TOTP truncation to 6 digits is the last 6 of the 8-digit code") {
            val secret = seed(20)
            for (t in timestamps) {
                val eight = Otp.totp(secret, t, 30, 8, TotpAlgorithm.SHA1)
                val six = Otp.totp(secret, t, 30, 6, TotpAlgorithm.SHA1)
                // RFC 4226 uses mod 10^digits, so 8 digits is NOT a simple
                // suffix of 6 digits.  What must hold is that 6 is the 8-digit
                // value mod 10^6.
                Check.eq((eight.toLong() % 1_000_000L).toString().padStart(6, '0'), six, "t=$t")
            }
        }

        Check.test("TOTP is stable inside a period and changes across a boundary") {
            val secret = seed(20)
            val a = Otp.totp(secret, 30, 30, 6, TotpAlgorithm.SHA1)
            val b = Otp.totp(secret, 59, 30, 6, TotpAlgorithm.SHA1)
            val c = Otp.totp(secret, 60, 30, 6, TotpAlgorithm.SHA1)
            Check.eq(a, b)
            Check.truth(a != c, "code must rotate at the period boundary")
        }

        Check.test("HOTP rejects implausible digit counts and empty secrets") {
            Check.truth(Check.fails { Otp.hotp(ByteArray(0), 0L, 6) } != null)
            Check.truth(Check.fails { Otp.hotp(seed(20), 0L, 4) } != null)
            Check.truth(Check.fails { Otp.hotp(seed(20), 0L, 12) } != null)
        }

        // -------------------------------------------------------------- base32
        Check.test("base32 decode matches RFC 4648 test vectors") {
            Check.eq("f", String(Otp.base32Decode("MY======")))
            Check.eq("fo", String(Otp.base32Decode("MZXQ====")))
            Check.eq("foo", String(Otp.base32Decode("MZXW6===")))
            Check.eq("foob", String(Otp.base32Decode("MZXW6YQ=")))
            Check.eq("fooba", String(Otp.base32Decode("MZXW6YTB")))
            Check.eq("foobar", String(Otp.base32Decode("MZXW6YTBOI======")))
        }

        Check.test("base32 tolerates lowercase, spaces and dashes from real exports") {
            val a = Otp.base32Decode("JBSWY3DPEHPK3PXP")
            val b = Otp.base32Decode("jbsw y3dp-ehpk 3pxp")
            Check.eqHex(`in`.evorez.vault.core.util.Bytes.toHex(a), b)
        }

        Check.test("base32 encode/decode round-trips arbitrary bytes") {
            val raw = `in`.evorez.vault.core.util.Bytes.random(37)
            Check.eqHex(`in`.evorez.vault.core.util.Bytes.toHex(raw), Otp.base32Decode(Otp.base32Encode(raw)))
        }

        Check.test("base32 rejects characters outside the alphabet") {
            Check.truth(Check.fails { Otp.base32Decode("JBSWY3DPEHPK3PX!") } != null)
        }

        // --------------------------------------------------------------- steam
        Check.test("Steam codes use the Steam alphabet and are stable per period") {
            val secret = Otp.base32Decode("JBSWY3DPEHPK3PXP")
            val code = Otp.steam(secret, 30L)
            Check.eq(Otp.STEAM_LENGTH, code.length)
            for (ch in code) Check.truth(ch in "23456789BCDFGHJKMNPQRTVWXY", "bad steam char $ch")
            Check.eq(code, Otp.steam(secret, 59L), "must not change inside the period")
            Check.eq(code, Otp.steam(secret, 30L))
        }

        Check.test("Steam code advances with the time step") {
            val secret = Otp.base32Decode("JBSWY3DPEHPK3PXP")
            Check.truth(Otp.steam(secret, 30L) != Otp.steam(secret, 60L))
        }

        Check.test("Steam encoding is the RFC 4226 truncated value in the Steam alphabet") {
            // Independent re-derivation: the dynamic-truncation value that HOTP
            // computes modulo 10^digits is the same 31-bit integer Steam divides
            // by 26 five times.
            val secret = seed(20)
            val alphabet = "23456789BCDFGHJKMNPQRTVWXY"
            val hotp8 = Otp.hotp(secret, 1L, 10, TotpAlgorithm.SHA1).toLong()
            var v = hotp8
            val sb = StringBuilder()
            repeat(5) { sb.append(alphabet[(v % alphabet.length).toInt()]); v /= alphabet.length }
            Check.eq(sb.toString(), Otp.steam(secret, 30L))
        }

        // ------------------------------------------------------------- slicing
        Check.test("secondsRemaining counts down and wraps to the period") {
            Check.eq(30, Otp.secondsRemaining(30, 0L))
            Check.eq(29, Otp.secondsRemaining(30, 1_000L))
            Check.eq(1, Otp.secondsRemaining(30, 29_000L))
            Check.eq(30, Otp.secondsRemaining(30, 30_000L))
        }

        Check.test("progress is the elapsed fraction of the period") {
            Check.truth(Otp.progress(30, 0L) == 0f)
            Check.truth(Math.abs(Otp.progress(30, 15_000L) - 0.5f) < 0.0001f)
        }

        // ------------------------------------------------------------- otpauth
        Check.test("otpauth URI parses issuer, label, algorithm, digits and period") {
            val uri = "otpauth://totp/GitHub:octocat?secret=JBSWY3DPEHPK3PXP&issuer=GitHub" +
                "&algorithm=SHA256&digits=8&period=60"
            val parsed = Otp.parseUri(uri)
            Check.eq("totp", parsed.type)
            Check.eq("octocat", parsed.label)
            Check.eq("GitHub", parsed.issuer)
            Check.eq("JBSWY3DPEHPK3PXP", parsed.secret)
            Check.eq(TotpAlgorithm.SHA256, parsed.algorithm)
            Check.eq(8, parsed.digits)
            Check.eq(60, parsed.period)
        }

        Check.test("otpauth URI falls back to the label prefix as issuer") {
            val parsed = Otp.parseUri("otpauth://totp/ACME%20Co:john.doe@example.com?secret=JBSWY3DPEHPK3PXP")
            Check.eq("ACME Co", parsed.issuer)
            Check.eq("john.doe@example.com", parsed.label)
        }

        Check.test("otpauth URI rejects missing secrets and non-otpauth input") {
            Check.truth(Check.fails { Otp.parseUri("otpauth://totp/x?issuer=y") } != null)
            Check.truth(Check.fails { Otp.parseUri("https://example.com") } != null)
            Check.truth(Check.fails { Otp.parseUri("otpauth://proprietary/x?secret=ABC") } != null)
        }

        Check.test("otpauth URI round-trips through buildUri") {
            val uri = Otp.buildUri("totp", "me@example.com", "Mail", "JBSWY3DPEHPK3PXP", TotpAlgorithm.SHA1, 6, 30)
            val parsed = Otp.parseUri(uri)
            Check.eq("Mail", parsed.issuer)
            Check.eq("me@example.com", parsed.label)
            Check.eq("JBSWY3DPEHPK3PXP", parsed.secret)
            Check.eq(30, parsed.period)
        }

        Check.test("isValidSecret accepts real secrets and rejects garbage") {
            Check.truth(Otp.isValidSecret("JBSWY3DPEHPK3PXP"))
            Check.truth(Otp.isValidSecret("jbsw y3dp ehpk 3pxp"))
            Check.truth(!Otp.isValidSecret(""))
            Check.truth(!Otp.isValidSecret("not base32 !!$$"))
        }
    }
}
