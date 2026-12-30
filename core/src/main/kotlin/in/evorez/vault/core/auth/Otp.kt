package `in`.evorez.vault.core.auth

import `in`.evorez.vault.core.model.TotpAlgorithm
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * One-time password engine.
 *
 * Implements the published standards directly on top of the platform MAC:
 *  - HOTP  RFC 4226 (HMAC-based, dynamic truncation)
 *  - TOTP  RFC 6238 (time-based, SHA-1/256/512)
 *  - Steam Guard (TOTP with a 26-symbol alphabet, five characters, period 30)
 *
 * All functions are pure: they never touch storage, the network or the clock
 * unless a timestamp is passed in.  That makes them directly testable against
 * the RFC vectors (see OtpTests).
 */
object Otp {

    /** Standard RFC 4648 base32 alphabet, as used by every QR/otpauth secret. */
    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /** Steam's display alphabet (no vowels, no 0/1). */
    private const val STEAM_ALPHABET = "23456789BCDFGHJKMNPQRTVWXY"

    const val STEAM_LENGTH = 5
    const val DEFAULT_PERIOD = 30
    const val DEFAULT_DIGITS = 6
    const val MAX_DIGITS = 10
    const val MIN_DIGITS = 6

    // ------------------------------------------------------------------ base32

    /**
     * Decodes base32 text.  Whitespace, dashes and padding are ignored and the
     * input is upper-cased, which is what real-world QR exports contain.
     */
    fun base32Decode(text: String): ByteArray {
        val clean = StringBuilder()
        for (ch in text) {
            if (ch == ' ' || ch == '-' || ch == '=' || ch == '\t' || ch == '\n' || ch == '\r') continue
            clean.append(ch.uppercaseChar())
        }
        val input = clean.toString()
        if (input.isEmpty()) return ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bitsLeft = 0
        for (ch in input) {
            val value = BASE32_ALPHABET.indexOf(ch)
            require(value >= 0) { "invalid base32 character: $ch" }
            buffer = (buffer shl 5) or value
            bitsLeft += 5
            if (bitsLeft >= 8) {
                bitsLeft -= 8
                out.write((buffer shr bitsLeft) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    fun base32Encode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder()
        var buffer = 0
        var bitsLeft = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bitsLeft += 8
            while (bitsLeft >= 5) {
                bitsLeft -= 5
                sb.append(BASE32_ALPHABET[(buffer shr bitsLeft) and 0x1F])
            }
        }
        if (bitsLeft > 0) sb.append(BASE32_ALPHABET[(buffer shl (5 - bitsLeft)) and 0x1F])
        return sb.toString()
    }

    // -------------------------------------------------------------- generation

    /**
     * HOTP (RFC 4226 section 5.3).  [counter] is the moving factor; [digits]
     * must be between 6 and 10.
     */
    fun hotp(secret: ByteArray, counter: Long, digits: Int = DEFAULT_DIGITS, algorithm: TotpAlgorithm = TotpAlgorithm.SHA1): String {
        require(secret.isNotEmpty()) { "secret must not be empty" }
        require(digits in MIN_DIGITS..MAX_DIGITS) { "digits must be between $MIN_DIGITS and $MAX_DIGITS" }
        val mac = javax.crypto.Mac.getInstance(algorithm.javaName)
        mac.init(javax.crypto.spec.SecretKeySpec(secret, algorithm.javaName))
        val msg = ByteArray(8)
        var c = counter
        for (i in 7 downTo 0) {
            msg[i] = (c and 0xFF).toByte()
            c = c ushr 8
        }
        val hash = mac.doFinal(msg)
        // Dynamic truncation: offset is the low nibble of the last byte.
        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        val modulo = MODULO_POWERS[digits] ?: 1_000_000L
        val code = binary % modulo
        val text = code.toString()
        return if (text.length >= digits) text else "0".repeat(digits - text.length) + text
    }

    private val MODULO_POWERS = longArrayOf(
        1L, 10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L,
        10_000_000L, 100_000_000L, 1_000_000_000L, 10_000_000_000L
    )

    /** TOTP (RFC 6238): HOTP with `counter = floor(unixSeconds / period)`. */
    fun totp(
        secret: ByteArray,
        unixSeconds: Long,
        period: Int = DEFAULT_PERIOD,
        digits: Int = DEFAULT_DIGITS,
        algorithm: TotpAlgorithm = TotpAlgorithm.SHA1
    ): String {
        require(period > 0) { "period must be positive" }
        val counter = Math.floorDiv(unixSeconds, period.toLong())
        return hotp(secret, counter, digits, algorithm)
    }

    /**
     * Steam Guard code: TOTP-HMAC-SHA1 over the 30 second step, then the 31-bit
     * truncated value is rendered in the Steam display alphabet.
     */
    fun steam(secret: ByteArray, unixSeconds: Long, period: Int = DEFAULT_PERIOD): String {
        require(secret.isNotEmpty()) { "secret must not be empty" }
        val counter = Math.floorDiv(unixSeconds, period.toLong())
        val mac = javax.crypto.Mac.getInstance("HmacSHA1")
        mac.init(javax.crypto.spec.SecretKeySpec(secret, "HmacSHA1"))
        val msg = ByteArray(8)
        var c = counter
        for (i in 7 downTo 0) {
            msg[i] = (c and 0xFF).toByte()
            c = c ushr 8
        }
        val hash = mac.doFinal(msg)
        val offset = hash[hash.size - 1].toInt() and 0x0F
        var binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        val sb = StringBuilder()
        repeat(STEAM_LENGTH) {
            sb.append(STEAM_ALPHABET[binary % STEAM_ALPHABET.length])
            binary /= STEAM_ALPHABET.length
        }
        return sb.toString()
    }

    /** Seconds until the current code expires, in `1..period`. */
    fun secondsRemaining(period: Int, nowMillis: Long): Int {
        val step = (nowMillis / 1000L) % period
        return (period - step).toInt().let { if (it <= 0) period else it }
    }

    /** Fraction of the period already elapsed, 0f..1f — drives the countdown ring. */
    fun progress(period: Int, nowMillis: Long): Float {
        val step = (nowMillis / 1000L) % period
        return step.toFloat() / period.toFloat()
    }

    // ---------------------------------------------------------------- otpauth

    /** Parsed `otpauth://` URI (Key URI format used by every authenticator). */
    data class OtpUri(
        val type: String,               // "totp" | "hotp" | "steam"
        val label: String,
        val issuer: String,
        val secret: String,
        val algorithm: TotpAlgorithm,
        val digits: Int,
        val period: Int,
        val counter: Long
    )

    fun parseUri(uri: String): OtpUri {
        val trimmed = uri.trim()
        require(trimmed.startsWith("otpauth://", ignoreCase = true)) { "not an otpauth URI" }
        val rest = trimmed.substring("otpauth://".length)
        val slash = rest.indexOf('/')
        val type = (if (slash >= 0) rest.substring(0, slash) else rest.substringBefore('?')).lowercase()
        require(type == "totp" || type == "hotp" || type == "steam") { "unsupported OTP type: $type" }
        val labelPart = if (slash >= 0) rest.substring(slash + 1).substringBefore('?') else ""
        val label = URLDecoder.decode(labelPart, "UTF-8")
        val query = if (rest.contains('?')) rest.substringAfter('?') else ""
        val params = HashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            if (idx < 0) continue
            val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8").lowercase()
            val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            params[k] = v
        }
        val secret = params["secret"] ?: throw IllegalArgumentException("otpauth URI has no secret")
        require(secret.isNotBlank()) { "otpauth URI has an empty secret" }
        val issuer = params["issuer"] ?: label.substringBefore(':', "").trim()
        val cleanLabel = if (label.contains(':')) label.substringAfter(':').trim() else label.trim()
        val digits = params["digits"]?.toIntOrNull() ?: DEFAULT_DIGITS
        require(digits in MIN_DIGITS..MAX_DIGITS) { "unsupported digit count: $digits" }
        val period = params["period"]?.toIntOrNull() ?: DEFAULT_PERIOD
        require(period > 0) { "period must be positive" }
        val counter = params["counter"]?.toLongOrNull() ?: 0L
        return OtpUri(
            type = type,
            label = cleanLabel.ifEmpty { issuer.ifEmpty { "Account" } },
            issuer = issuer,
            secret = secret.replace(" ", "").uppercase(),
            algorithm = TotpAlgorithm.fromWire(params["algorithm"] ?: "SHA1"),
            digits = digits,
            period = period,
            counter = counter
        )
    }

    fun buildUri(
        type: String,
        label: String,
        issuer: String,
        secret: String,
        algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
        digits: Int = DEFAULT_DIGITS,
        period: Int = DEFAULT_PERIOD,
        counter: Long = 0
    ): String {
        val enc = { s: String -> URLEncoder.encode(s, "UTF-8").replace("+", "%20") }
        val fullLabel = if (issuer.isNotEmpty()) "${enc(issuer)}:${enc(label)}" else enc(label)
        val sb = StringBuilder("otpauth://").append(type).append('/').append(fullLabel)
        sb.append("?secret=").append(secret)
        if (issuer.isNotEmpty()) sb.append("&issuer=").append(enc(issuer))
        sb.append("&algorithm=").append(algorithm.wire)
        sb.append("&digits=").append(digits)
        if (type == "hotp") sb.append("&counter=").append(counter) else sb.append("&period=").append(period)
        return sb.toString()
    }

    /** Validates a manually entered secret without throwing. */
    fun isValidSecret(secret: String): Boolean = try {
        base32Decode(secret).isNotEmpty()
    } catch (t: Throwable) {
        false
    }
}
