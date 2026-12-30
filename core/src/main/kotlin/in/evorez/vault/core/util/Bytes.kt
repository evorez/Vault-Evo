package `in`.evorez.vault.core.util

import java.security.SecureRandom
import java.util.Base64

/**
 * Byte helpers shared by every layer of the vault.
 *
 * Nothing in this file logs, caches or copies secret material anywhere it is
 * not strictly required.
 */
object Bytes {

    private val HEX = "0123456789abcdef".toCharArray()

    fun random(count: Int): ByteArray {
        require(count >= 0) { "count must be >= 0" }
        val out = ByteArray(count)
        Rng.nextBytes(out)
        return out
    }

    fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    fun fromHex(text: String): ByteArray {
        require(text.length % 2 == 0) { "hex string must have an even length" }
        val out = ByteArray(text.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(text[i * 2], 16)
            val lo = Character.digit(text[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "invalid hex character" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun base64Encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun base64Decode(text: String): ByteArray = Base64.getDecoder().decode(text)

    /** Best-effort wipe. The JVM makes no guarantee, so treat this as hygiene only. */
    fun wipe(bytes: ByteArray?) {
        if (bytes != null) java.util.Arrays.fill(bytes, 0.toByte())
    }

    fun wipe(chars: CharArray?) {
        if (chars != null) java.util.Arrays.fill(chars, '\u0000')
    }

    /**
     * Constant-time comparison. Used for MAC verification so that a naive
     * byte-by-byte loop cannot leak timing information.
     */
    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }
}

/** Single shared [SecureRandom] instance. */
object Rng {
    private val random: SecureRandom = SecureRandom()

    fun nextBytes(out: ByteArray) {
        if (out.isEmpty()) return
        random.nextBytes(out)
    }

    fun nextLong(): Long = random.nextLong()

    /**
     * Uniform integer in `[0, bound)`.  Rejection sampling keeps the
     * distribution free of modulo bias, which matters for generated passwords.
     */
    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be > 0" }
        // Use nextInt() rejection to avoid bias.
        val limit = Int.MAX_VALUE - (Int.MAX_VALUE % bound) - 1
        while (true) {
            val v = random.nextInt()
            if (v <= limit) return Math.floorMod(v, bound)
        }
    }
}
