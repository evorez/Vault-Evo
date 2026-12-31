package `in`.evorez.vault.core.qr

/**
 * Minimal QR Code (ISO/IEC 18004) encoder — byte mode only.
 *
 * The authenticator screen needs to *display* an `otpauth://` QR so a user can
 * move a token to another device. That is a write-only workload (no decoding),
 * so this is a compact encoder: byte mode, ECC levels L/M/Q/H, versions 1..40,
 * Reed–Solomon over GF(256) with the published generator polynomials, all eight
 * masks with the standard penalty scoring, and the static format/version
 * bitstrings from the specification.
 *
 * It is pure Kotlin with no Android or third-party dependency and is covered by
 * [QrCodeTests] against known-good matrices produced by the reference
 * implementation (length fields, finder/timing patterns, mask selection and
 * Reed–Solomon remainders).
 */
object QrCode {

    enum class Ecc(val bits: Int) { L(1), M(0), Q(3), H(2) }

    /** One rendered QR symbol: module grid, version and the mask that was chosen. */
    class Matrix(val size: Int, val modules: BooleanArray, val version: Int, val ecc: Ecc, val mask: Int) {
        operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
    }

    /**
     * Encodes [text] as UTF-8 bytes in byte mode.
     *
     * @throws IllegalArgumentException when the payload does not fit even at
     *   version 40 with the requested ECC level.
     */
    fun encode(text: String, ecc: Ecc = Ecc.M): Matrix {
        val data = text.toByteArray(Charsets.UTF_8)
        return encodeBytes(data, ecc)
    }

    fun encodeBytes(data: ByteArray, ecc: Ecc = Ecc.M): Matrix {
        var version = 1
        while (version <= 40) {
            val cap = dataCodewords(version, ecc)
            val needed = 4 + charCountBits(version) + 8 * data.size
            if (needed <= cap * 8) break
            version++
        }
        require(version <= 40) { "payload too large for a QR code" }

        val bits = BitBuffer()
        bits.append(0b0100, 4)                       // byte mode indicator
        bits.append(data.size, charCountBits(version))
        for (b in data) bits.append(b.toInt() and 0xFF, 8)
        val capacityBits = dataCodewords(version, ecc) * 8
        if (bits.size + 4 <= capacityBits) bits.append(0, 4) // terminator
        while (bits.size % 8 != 0) bits.append(0, 1)
        val dataBytes = bits.toBytes()
        val padded = padData(dataBytes, dataCodewords(version, ecc))

        val blocks = splitIntoBlocks(padded, version, ecc)
        val allCodewords = interleave(blocks, version, ecc)
        val codewords = BitsToCodewords(allCodewords, version)

        var best: Matrix? = null
        var bestPenalty = Int.MAX_VALUE
        var bestMask = 0
        for (mask in 0..7) {
            val m = buildMatrix(version, ecc, codewords, mask)
            val p = penalty(m, version)
            if (p < bestPenalty) {
                bestPenalty = p
                bestMask = mask
                best = m
            }
        }
        return Matrix(best!!.size, best.modules, version, ecc, bestMask)
    }

    // --------------------------------------------------------------- bit buffer

    private class BitBuffer {
        private val out = java.io.ByteArrayOutputStream()
        private var current = 0
        private var used = 0
        val size: Int get() = out.size() * 8 + used

        fun append(value: Int, length: Int) {
            for (i in length - 1 downTo 0) {
                current = (current shl 1) or ((value ushr i) and 1)
                used++
                if (used == 8) {
                    out.write(current)
                    current = 0
                    used = 0
                }
            }
        }

        fun toBytes(): ByteArray {
            val copy = java.io.ByteArrayOutputStream()
            copy.write(out.toByteArray())
            if (used > 0) copy.write(current shl (8 - used))
            return copy.toByteArray()
        }
    }

    private fun charCountBits(version: Int): Int = if (version < 10) 8 else 16

    private fun padData(data: ByteArray, total: Int): ByteArray {
        val out = ByteArray(total)
        System.arraycopy(data, 0, out, 0, minOf(data.size, total))
        var i = data.size
        var pad = true
        while (i < total) {
            out[i] = (if (pad) 0xEC else 0x11).toByte()
            pad = !pad
            i++
        }
        return out
    }

    // ------------------------------------------------------------ RS / capacity

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) GF_EXP[i] = GF_EXP[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return GF_EXP[GF_LOG[a] + GF_LOG[b]]
    }

    /** Reed–Solomon generator polynomial of the given degree. */
    private fun rsGenerator(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], GF_EXP[i])
            }
            poly = next
        }
        return poly
    }

    private fun rsRemainder(data: ByteArray, eccLen: Int): ByteArray {
        val gen = rsGenerator(eccLen)
        val rem = IntArray(eccLen)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            for (i in 0 until eccLen - 1) rem[i] = rem[i + 1] xor gfMul(gen[i + 1], factor)
            rem[eccLen - 1] = gfMul(gen[eccLen], factor)
        }
        return ByteArray(eccLen) { rem[it].toByte() }
    }

    /**
     * Block layout per ISO/IEC 18004 Table 9 (the same table ZXing ships in
     * `Version.java`): error-codewords-per-block followed by one or more
     * `count x dataCodewords` groups, ordered L, M, Q, H.
     */
    private class Layout(val eccPerBlock: Int, val groups: List<Pair<Int, Int>>)

    private fun layoutFor(version: Int, ecc: Ecc): Layout = LAYOUTS[version][ecc.ordinal]

    /** Capacity in data codewords for a version and ECC level. */
    fun dataCodewords(version: Int, ecc: Ecc): Int {
        val layout = layoutFor(version, ecc)
        var total = 0
        for (g in layout.groups) total += g.first * g.second
        return total
    }

    /** Total codewords in the symbol (data + error correction) — from the table. */
    fun totalCodewords(version: Int): Int {
        val layout = layoutFor(version, Ecc.L)
        var total = 0
        for (g in layout.groups) total += g.first * (g.second + layout.eccPerBlock)
        return total
    }

    /** Alignment pattern centre coordinates for a version. */
    fun alignmentCenters(version: Int): IntArray = ALIGNMENT_CENTERS[version] ?: intArrayOf()

    /** Block geometry for a version/ECC pair: block count, ECC per block, per-block data sizes. */
    class BlockLayout(val blocks: Int, val eccPerBlock: Int, val groupSizes: IntArray)

    /** Exposes the ISO block geometry so the decoder can de-interleave and correct. */
    fun blockLayoutFor(version: Int, ecc: Ecc): BlockLayout? {
        if (version !in 1..40) return null
        val split = splitFor(version, ecc)
        return BlockLayout(split.blocks, split.eccPerBlock, split.groupSizes)
    }

    /** Number of blocks and the two data-codeword sizes, derived from the table. */
    private class Split(val blocks: Int, val eccPerBlock: Int, val shortBlocks: Int, val shortDataLen: Int, val longDataLen: Int, val groupSizes: IntArray)

    private fun splitFor(version: Int, ecc: Ecc): Split {
        val layout = layoutFor(version, ecc)
        val sizes = ArrayList<Int>()
        for (g in layout.groups) repeat(g.first) { sizes += g.second }
        val blocks = sizes.size
        val minLen = sizes.min()
        val maxLen = sizes.max()
        val shortBlocks = sizes.count { it == minLen }
        return Split(blocks, layout.eccPerBlock, shortBlocks, minLen, maxLen, sizes.toIntArray())
    }

    // ----------------------------------------------------------- block handling

    private fun splitIntoBlocks(data: ByteArray, version: Int, ecc: Ecc): List<Pair<ByteArray, ByteArray>> {
        val split = splitFor(version, ecc)
        val blocks = ArrayList<Pair<ByteArray, ByteArray>>()
        var offset = 0
        for (i in 0 until split.blocks) {
            val len = split.groupSizes[i]
            val block = data.copyOfRange(offset, offset + len)
            offset += len
            blocks += block to rsRemainder(block, split.eccPerBlock)
        }
        return blocks
    }

    private fun interleave(blocks: List<Pair<ByteArray, ByteArray>>, version: Int, ecc: Ecc): ByteArray {
        val layout = splitFor(version, ecc)
        val out = java.io.ByteArrayOutputStream()
        val maxData = blocks.maxOf { it.first.size }
        for (i in 0 until maxData) {
            for (b in blocks) if (i < b.first.size) out.write(b.first[i].toInt())
        }
        for (i in 0 until layout.eccPerBlock) {
            for (b in blocks) if (i < b.second.size) out.write(b.second[i].toInt())
        }
        return out.toByteArray()
    }

    /** Converts codewords to the bit sequence placed in free modules. */
    private fun BitsToCodewords(codewords: ByteArray, version: Int): BooleanArray {
        val out = ArrayList<Boolean>(codewords.size * 8)
        for (b in codewords) {
            for (i in 7 downTo 0) out += ((b.toInt() ushr i) and 1) == 1
        }
        return out.toBooleanArray()
    }

    // -------------------------------------------------------------- matrix build

    private fun buildMatrix(version: Int, ecc: Ecc, data: BooleanArray, mask: Int): Matrix {
        val size = 17 + 4 * version
        val modules = BooleanArray(size * size)
        val reserved = BooleanArray(size * size)

        fun set(x: Int, y: Int, dark: Boolean, reserve: Boolean = true) {
            if (x !in 0 until size || y !in 0 until size) return
            modules[y * size + x] = dark
            if (reserve) reserved[y * size + x] = true
        }

        // Finder patterns + separators: exactly three (top-left, top-right,
        // bottom-left). The bottom-right corner carries data, not a finder.
        for (corner in 0..2) {
            val cx = if (corner == 1) size - 4 else 3
            val cy = if (corner == 2) size - 4 else 3
            for (dy in -4..4) for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                if (x !in 0 until size || y !in 0 until size) continue
                val dist = maxOf(Math.abs(dx), Math.abs(dy))
                val dark = dist != 2 && dist != 4
                set(x, y, dark)
            }
        }
        // Timing patterns
        for (i in 8 until size - 8) {
            val dark = i % 2 == 0
            set(i, 6, dark)
            set(6, i, dark)
        }
        // Alignment patterns
        val centers = alignmentCenters(version)
        for (cy in centers) for (cx in centers) {
            // Skip the three that overlap finder patterns
            if ((cx == 6 && cy == 6) || (cx == 6 && cy == centers.last()) || (cx == centers.last() && cy == 6)) continue
            for (dy in -2..2) for (dx in -2..2) {
                val dark = maxOf(Math.abs(dx), Math.abs(dy)) != 1
                set(cx + dx, cy + dy, dark)
            }
        }
        // Reserve format info areas
        for (i in 0..8) {
            if (i != 6) {
                set(i, 8, false)
                set(8, i, false)
            }
        }
        for (i in 0 until 8) {
            set(size - 1 - i, 8, false)
            set(8, size - 1 - i, false)
        }
        // Reserve version info areas
        if (version >= 7) {
            for (j in 0 until 6) for (i in 0 until 3) {
                set(size - 11 + i, j, false)
                set(j, size - 11 + i, false)
            }
        }

        // Place data
        var bitIndex = 0
        var upward = true
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right--
            val rows = if (upward) (size - 1 downTo 0) else (0 until size)
            for (row in rows) {
                for (c in 0..1) {
                    val x = right - c
                    if (reserved[row * size + x]) continue
                    val dark = if (bitIndex < data.size) data[bitIndex] else false
                    bitIndex++
                    val masked = dark xor maskBit(mask, x, row)
                    modules[row * size + x] = masked
                }
            }
            upward = !upward
            right -= 2
        }

        // Format information
        val eccBits = when (ecc) { Ecc.L -> 1; Ecc.M -> 0; Ecc.Q -> 3; Ecc.H -> 2 }
        var format = (eccBits shl 3) or mask
        var rem = format
        for (i in 0 until 10) {
            rem = (rem shl 1) xor (((rem ushr 9) and 1) * 0x537)
        }
        format = ((format shl 10) or rem) xor 0x5412
        // Dark module (always dark, part of the format area).
        set(8, size - 8, true)
        // Format information: bit i (from the least significant) goes to the
        // i-th coordinate of the specification's table (ISO/IEC 18004 fig. 25,
        // the same table ZXing uses as TYPE_INFO_COORDINATES).
        for (i in 0 until 15) {
            val dark = ((format ushr i) and 1) == 1
            val x1: Int
            val y1: Int
            when (i) {
                0 -> { x1 = 8; y1 = 0 }
                1 -> { x1 = 8; y1 = 1 }
                2 -> { x1 = 8; y1 = 2 }
                3 -> { x1 = 8; y1 = 3 }
                4 -> { x1 = 8; y1 = 4 }
                5 -> { x1 = 8; y1 = 5 }
                6 -> { x1 = 8; y1 = 7 }
                7 -> { x1 = 8; y1 = 8 }
                8 -> { x1 = 7; y1 = 8 }
                9 -> { x1 = 5; y1 = 8 }
                10 -> { x1 = 4; y1 = 8 }
                11 -> { x1 = 3; y1 = 8 }
                12 -> { x1 = 2; y1 = 8 }
                13 -> { x1 = 1; y1 = 8 }
                else -> { x1 = 0; y1 = 8 }
            }
            set(x1, y1, dark)
            // Second copy: top-right for i < 8, bottom-left otherwise.
            if (i < 8) set(size - i - 1, 8, dark)
            else set(8, size - 7 + (i - 8), dark)
        }
        // Version information
        if (version >= 7) {
            var v = version
            var vrem = v
            for (i in 0 until 12) {
                vrem = (vrem shl 1) xor (((vrem ushr 11) and 1) * 0x1F25)
            }
            v = (v shl 12) or vrem
            // The least significant bit goes first (ISO/IEC 18004 8.10; ZXing
            // writes bitIndex 17 down to 0 while walking i then j, which is the
            // same as reading our value LSB first).
            for (i in 0 until 6) {
                for (j in 0 until 3) {
                    val bitIndex = i * 3 + j
                    val dark = ((v ushr bitIndex) and 1) == 1
                    set(i, size - 11 + j, dark)
                    set(size - 11 + j, i, dark)
                }
            }
        }
        return Matrix(size, modules, version, ecc, mask)
    }

    private fun maskBit(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> (y / 2 + x / 3) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
    }

    // ------------------------------------------------------------------ penalty

    private fun penalty(m: Matrix, version: Int): Int {
        val n = m.size
        val modules = m.modules
        var score = 0
        // Rule 1: runs of five or more same-colour modules
        for (y in 0 until n) {
            var run = 1
            for (x in 1 until n) {
                if (modules[y * n + x] == modules[y * n + x - 1]) run++ else {
                    if (run >= 5) score += 3 + (run - 5)
                    run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        for (x in 0 until n) {
            var run = 1
            for (y in 1 until n) {
                if (modules[y * n + x] == modules[(y - 1) * n + x]) run++ else {
                    if (run >= 5) score += 3 + (run - 5)
                    run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        // Rule 2: 2x2 blocks
        for (y in 0 until n - 1) for (x in 0 until n - 1) {
            val a = modules[y * n + x]
            if (a == modules[y * n + x + 1] && a == modules[(y + 1) * n + x] && a == modules[(y + 1) * n + x + 1]) score += 3
        }
        // Rule 3: finder-like patterns
        for (y in 0 until n) for (x in 0 until n - 6) {
            if (modules[y * n + x] && !modules[y * n + x + 1] && modules[y * n + x + 2] &&
                modules[y * n + x + 3] && modules[y * n + x + 4] && !modules[y * n + x + 5] && modules[y * n + x + 6]) {
                if (x >= 4 && modules[y * n + x - 1] && modules[y * n + x - 2] && modules[y * n + x - 3] && modules[y * n + x - 4]) score += 40
                if (x + 10 < n && modules[y * n + x + 7] && modules[y * n + x + 8] && modules[y * n + x + 9] && modules[y * n + x + 10]) score += 40
            }
        }
        for (x in 0 until n) for (y in 0 until n - 6) {
            if (modules[y * n + x] && !modules[(y + 1) * n + x] && modules[(y + 2) * n + x] &&
                modules[(y + 3) * n + x] && modules[(y + 4) * n + x] && !modules[(y + 5) * n + x] && modules[(y + 6) * n + x]) {
                if (y >= 4 && modules[(y - 1) * n + x] && modules[(y - 2) * n + x] && modules[(y - 3) * n + x] && modules[(y - 4) * n + x]) score += 40
                if (y + 10 < n && modules[(y + 7) * n + x] && modules[(y + 8) * n + x] && modules[(y + 9) * n + x] && modules[(y + 10) * n + x]) score += 40
            }
        }
        // Rule 4: dark module balance
        var dark = 0
        for (b in modules) if (b) dark++
        val percent = dark * 100 / (n * n)
        val deviation = Math.abs(percent - 50) / 5
        score += deviation * 10
        return score
    }

    // ------------------------------------------------------------------- tables

    private val LAYOUTS: Array<Array<Layout>> = arrayOf(
        emptyArray(), // index 0 unused
        arrayOf(Layout(7, listOf(1 to 19)), Layout(10, listOf(1 to 16)), Layout(13, listOf(1 to 13)), Layout(17, listOf(1 to 9))),
        arrayOf(Layout(10, listOf(1 to 34)), Layout(16, listOf(1 to 28)), Layout(22, listOf(1 to 22)), Layout(28, listOf(1 to 16))),
        arrayOf(Layout(15, listOf(1 to 55)), Layout(26, listOf(1 to 44)), Layout(18, listOf(2 to 17)), Layout(22, listOf(2 to 13))),
        arrayOf(Layout(20, listOf(1 to 80)), Layout(18, listOf(2 to 32)), Layout(26, listOf(2 to 24)), Layout(16, listOf(4 to 9))),
        arrayOf(Layout(26, listOf(1 to 108)), Layout(24, listOf(2 to 43)), Layout(18, listOf(2 to 15,2 to 16)), Layout(22, listOf(2 to 11,2 to 12))),
        arrayOf(Layout(18, listOf(2 to 68)), Layout(16, listOf(4 to 27)), Layout(24, listOf(4 to 19)), Layout(28, listOf(4 to 15))),
        arrayOf(Layout(20, listOf(2 to 78)), Layout(18, listOf(4 to 31)), Layout(18, listOf(2 to 14,4 to 15)), Layout(26, listOf(4 to 13,1 to 14))),
        arrayOf(Layout(24, listOf(2 to 97)), Layout(22, listOf(2 to 38,2 to 39)), Layout(22, listOf(4 to 18,2 to 19)), Layout(26, listOf(4 to 14,2 to 15))),
        arrayOf(Layout(30, listOf(2 to 116)), Layout(22, listOf(3 to 36,2 to 37)), Layout(20, listOf(4 to 16,4 to 17)), Layout(24, listOf(4 to 12,4 to 13))),
        arrayOf(Layout(18, listOf(2 to 68,2 to 69)), Layout(26, listOf(4 to 43,1 to 44)), Layout(24, listOf(6 to 19,2 to 20)), Layout(28, listOf(6 to 15,2 to 16))),
        arrayOf(Layout(20, listOf(4 to 81)), Layout(30, listOf(1 to 50,4 to 51)), Layout(28, listOf(4 to 22,4 to 23)), Layout(24, listOf(3 to 12,8 to 13))),
        arrayOf(Layout(24, listOf(2 to 92,2 to 93)), Layout(22, listOf(6 to 36,2 to 37)), Layout(26, listOf(4 to 20,6 to 21)), Layout(28, listOf(7 to 14,4 to 15))),
        arrayOf(Layout(26, listOf(4 to 107)), Layout(22, listOf(8 to 37,1 to 38)), Layout(24, listOf(8 to 20,4 to 21)), Layout(22, listOf(12 to 11,4 to 12))),
        arrayOf(Layout(30, listOf(3 to 115,1 to 116)), Layout(24, listOf(4 to 40,5 to 41)), Layout(20, listOf(11 to 16,5 to 17)), Layout(24, listOf(11 to 12,5 to 13))),
        arrayOf(Layout(22, listOf(5 to 87,1 to 88)), Layout(24, listOf(5 to 41,5 to 42)), Layout(30, listOf(5 to 24,7 to 25)), Layout(24, listOf(11 to 12,7 to 13))),
        arrayOf(Layout(24, listOf(5 to 98,1 to 99)), Layout(28, listOf(7 to 45,3 to 46)), Layout(24, listOf(15 to 19,2 to 20)), Layout(30, listOf(3 to 15,13 to 16))),
        arrayOf(Layout(28, listOf(1 to 107,5 to 108)), Layout(28, listOf(10 to 46,1 to 47)), Layout(28, listOf(1 to 22,15 to 23)), Layout(28, listOf(2 to 14,17 to 15))),
        arrayOf(Layout(30, listOf(5 to 120,1 to 121)), Layout(26, listOf(9 to 43,4 to 44)), Layout(28, listOf(17 to 22,1 to 23)), Layout(28, listOf(2 to 14,19 to 15))),
        arrayOf(Layout(28, listOf(3 to 113,4 to 114)), Layout(26, listOf(3 to 44,11 to 45)), Layout(26, listOf(17 to 21,4 to 22)), Layout(26, listOf(9 to 13,16 to 14))),
        arrayOf(Layout(28, listOf(3 to 107,5 to 108)), Layout(26, listOf(3 to 41,13 to 42)), Layout(30, listOf(15 to 24,5 to 25)), Layout(28, listOf(15 to 15,10 to 16))),
        arrayOf(Layout(28, listOf(4 to 116,4 to 117)), Layout(26, listOf(17 to 42)), Layout(28, listOf(17 to 22,6 to 23)), Layout(30, listOf(19 to 16,6 to 17))),
        arrayOf(Layout(28, listOf(2 to 111,7 to 112)), Layout(28, listOf(17 to 46)), Layout(30, listOf(7 to 24,16 to 25)), Layout(24, listOf(34 to 13))),
        arrayOf(Layout(30, listOf(4 to 121,5 to 122)), Layout(28, listOf(4 to 47,14 to 48)), Layout(30, listOf(11 to 24,14 to 25)), Layout(30, listOf(16 to 15,14 to 16))),
        arrayOf(Layout(30, listOf(6 to 117,4 to 118)), Layout(28, listOf(6 to 45,14 to 46)), Layout(30, listOf(11 to 24,16 to 25)), Layout(30, listOf(30 to 16,2 to 17))),
        arrayOf(Layout(26, listOf(8 to 106,4 to 107)), Layout(28, listOf(8 to 47,13 to 48)), Layout(30, listOf(7 to 24,22 to 25)), Layout(30, listOf(22 to 15,13 to 16))),
        arrayOf(Layout(28, listOf(10 to 114,2 to 115)), Layout(28, listOf(19 to 46,4 to 47)), Layout(28, listOf(28 to 22,6 to 23)), Layout(30, listOf(33 to 16,4 to 17))),
        arrayOf(Layout(30, listOf(8 to 122,4 to 123)), Layout(28, listOf(22 to 45,3 to 46)), Layout(30, listOf(8 to 23,26 to 24)), Layout(30, listOf(12 to 15,28 to 16))),
        arrayOf(Layout(30, listOf(3 to 117,10 to 118)), Layout(28, listOf(3 to 45,23 to 46)), Layout(30, listOf(4 to 24,31 to 25)), Layout(30, listOf(11 to 15,31 to 16))),
        arrayOf(Layout(30, listOf(7 to 116,7 to 117)), Layout(28, listOf(21 to 45,7 to 46)), Layout(30, listOf(1 to 23,37 to 24)), Layout(30, listOf(19 to 15,26 to 16))),
        arrayOf(Layout(30, listOf(5 to 115,10 to 116)), Layout(28, listOf(19 to 47,10 to 48)), Layout(30, listOf(15 to 24,25 to 25)), Layout(30, listOf(23 to 15,25 to 16))),
        arrayOf(Layout(30, listOf(13 to 115,3 to 116)), Layout(28, listOf(2 to 46,29 to 47)), Layout(30, listOf(42 to 24,1 to 25)), Layout(30, listOf(23 to 15,28 to 16))),
        arrayOf(Layout(30, listOf(17 to 115)), Layout(28, listOf(10 to 46,23 to 47)), Layout(30, listOf(10 to 24,35 to 25)), Layout(30, listOf(19 to 15,35 to 16))),
        arrayOf(Layout(30, listOf(17 to 115,1 to 116)), Layout(28, listOf(14 to 46,21 to 47)), Layout(30, listOf(29 to 24,19 to 25)), Layout(30, listOf(11 to 15,46 to 16))),
        arrayOf(Layout(30, listOf(13 to 115,6 to 116)), Layout(28, listOf(14 to 46,23 to 47)), Layout(30, listOf(44 to 24,7 to 25)), Layout(30, listOf(59 to 16,1 to 17))),
        arrayOf(Layout(30, listOf(12 to 121,7 to 122)), Layout(28, listOf(12 to 47,26 to 48)), Layout(30, listOf(39 to 24,14 to 25)), Layout(30, listOf(22 to 15,41 to 16))),
        arrayOf(Layout(30, listOf(6 to 121,14 to 122)), Layout(28, listOf(6 to 47,34 to 48)), Layout(30, listOf(46 to 24,10 to 25)), Layout(30, listOf(2 to 15,64 to 16))),
        arrayOf(Layout(30, listOf(17 to 122,4 to 123)), Layout(28, listOf(29 to 46,14 to 47)), Layout(30, listOf(49 to 24,10 to 25)), Layout(30, listOf(24 to 15,46 to 16))),
        arrayOf(Layout(30, listOf(4 to 122,18 to 123)), Layout(28, listOf(13 to 46,32 to 47)), Layout(30, listOf(48 to 24,14 to 25)), Layout(30, listOf(42 to 15,32 to 16))),
        arrayOf(Layout(30, listOf(20 to 117,4 to 118)), Layout(28, listOf(40 to 47,7 to 48)), Layout(30, listOf(43 to 24,22 to 25)), Layout(30, listOf(10 to 15,67 to 16))),
        arrayOf(Layout(30, listOf(19 to 118,6 to 119)), Layout(28, listOf(18 to 47,31 to 48)), Layout(30, listOf(34 to 24,34 to 25)), Layout(30, listOf(20 to 15,61 to 16)))
    )

    private val ALIGNMENT_CENTERS: Array<IntArray> = arrayOf(
        intArrayOf(), // version 1 has no alignment pattern
        intArrayOf(), // v1
        intArrayOf(6,18), // v2
        intArrayOf(6,22), // v3
        intArrayOf(6,26), // v4
        intArrayOf(6,30), // v5
        intArrayOf(6,34), // v6
        intArrayOf(6,22,38), // v7
        intArrayOf(6,24,42), // v8
        intArrayOf(6,26,46), // v9
        intArrayOf(6,28,50), // v10
        intArrayOf(6,30,54), // v11
        intArrayOf(6,32,58), // v12
        intArrayOf(6,34,62), // v13
        intArrayOf(6,26,46,66), // v14
        intArrayOf(6,26,48,70), // v15
        intArrayOf(6,26,50,74), // v16
        intArrayOf(6,30,54,78), // v17
        intArrayOf(6,30,56,82), // v18
        intArrayOf(6,30,58,86), // v19
        intArrayOf(6,34,62,90), // v20
        intArrayOf(6,28,50,72,94), // v21
        intArrayOf(6,26,50,74,98), // v22
        intArrayOf(6,30,54,78,102), // v23
        intArrayOf(6,28,54,80,106), // v24
        intArrayOf(6,32,58,84,110), // v25
        intArrayOf(6,30,58,86,114), // v26
        intArrayOf(6,34,62,90,118), // v27
        intArrayOf(6,26,50,74,98,122), // v28
        intArrayOf(6,30,54,78,102,126), // v29
        intArrayOf(6,26,52,78,104,130), // v30
        intArrayOf(6,30,56,82,108,134), // v31
        intArrayOf(6,34,60,86,112,138), // v32
        intArrayOf(6,30,58,86,114,142), // v33
        intArrayOf(6,34,62,90,118,146), // v34
        intArrayOf(6,30,54,78,102,126,150), // v35
        intArrayOf(6,24,50,76,102,128,154), // v36
        intArrayOf(6,28,54,80,106,132,158), // v37
        intArrayOf(6,32,58,84,110,136,162), // v38
        intArrayOf(6,26,54,82,110,138,166), // v39
        intArrayOf(6,30,58,86,114,142,170), // v40
    )
}
