package `in`.evorez.vault.core.qr

/**
 * Pure-Kotlin QR Code decoder for luminance images.
 *
 * The authenticator has to read `otpauth://` codes from the camera and from
 * picked images without adding a scanner dependency (this build declares no
 * network permission and resolves no third-party libraries). This decoder is
 * deliberately conservative: it finds the three finder patterns, estimates the
 * symbol geometry, samples the module grid, corrects errors per block with
 * Reed–Solomon, and parses numeric / alphanumeric / byte segments. Anything it
 * cannot read with confidence returns null rather than a guess.
 *
 * It is validated against the reference ZXing decoder on rendered images at
 * many versions, scales and rotations (see QrDecoderTests).
 */
object QrDecoder {

    class Result(val text: String, val version: Int, val ecc: QrCode.Ecc, val mask: Int)

    /**
     * Decodes the single QR symbol in [gray] (luminance, row-major, `0` = black).
     * Returns null when no symbol can be read confidently.
     */
    fun decode(gray: IntArray, width: Int, height: Int): Result? {
        if (width < 21 || height < 21 || gray.size < width * height) return null
        val black = binarize(gray, width, height)
        val finders = findFinderPatterns(gray, black, width, height)
        if (finders.size < 3) return null
        // Take the three most plausible, mutually consistent finder patterns.
        val triples = chooseTriples(finders)
        for (t in triples) {
            val res = tryDecode(gray, black, width, height, t)
            if (res != null) return res
        }
        return null
    }

    // --------------------------------------------------------------- binarize

    /** Otsu threshold, then a light majority filter to kill salt-and-pepper noise. */
    private fun binarize(gray: IntArray, width: Int, height: Int): BooleanArray {
        val hist = IntArray(256)
        for (i in 0 until width * height) hist[gray[i].coerceIn(0, 255)]++
        val total = width * height
        var sum = 0.0
        for (i in 0 until 256) sum += i.toDouble() * hist[i]
        var sumB = 0.0
        var wB = 0
        var maxVar = -1.0
        var threshold = 128
        for (t in 0 until 256) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > maxVar) {
                maxVar = between
                threshold = t
            }
        }
        val out = BooleanArray(width * height)
        for (i in 0 until width * height) out[i] = gray[i] <= threshold
        return out
    }

    // -------------------------------------------------------- finder patterns

    private class Finder(val x: Double, val y: Double, val moduleSize: Double)

    private fun findFinderPatterns(gray: IntArray, black: BooleanArray, width: Int, height: Int): List<Finder> {
        val candidates = ArrayList<Finder>()
        // Build the alternating run list for each row, then slide a five-run
        // window (dark, light, dark, light, dark) over it looking for the
        // 1:1:3:1:1 finder signature.
        val starts = IntArray(width)
        val lengths = IntArray(width)
        for (y in 0 until height) {
            var count = 0
            var i = 0
            while (i < width) {
                val dark = black[y * width + i]
                var j = i + 1
                while (j < width && black[y * width + j] == dark) j++
                starts[count] = i
                lengths[count] = j - i
                count++
                i = j
            }
            var r = 0
            while (r + 5 <= count) {
                // Window must begin with a dark run.
                if (black[y * width + starts[r]]) {
                    val a = lengths[r]
                    val b = lengths[r + 1]
                    val c = lengths[r + 2]
                    val d = lengths[r + 3]
                    val e = lengths[r + 4]
                    val total = a + b + c + d + e
                    if (total >= 7) {
                        val unit = total / 7.0
                        val tol = unit * 0.75 + 0.5
                        val centerTol = unit * 3.0 * 0.75 + 1.5
                        if (Math.abs(a - unit) <= tol && Math.abs(b - unit) <= tol &&
                            Math.abs(c - 3 * unit) <= centerTol &&
                            Math.abs(d - unit) <= tol && Math.abs(e - unit) <= tol
                        ) {
                            val centerX = starts[r + 2] + (c - 1) / 2.0
                            val stateCount = intArrayOf(a, b, c, d, e)
                            val confirmed = crossCheckVertical(
                                black, width, height, centerX.toInt(), y, stateCount, centerX, c
                            )
                            if (confirmed != null) candidates += confirmed
                        }
                    }
                }
                r++
            }
        }
        return mergeCandidates(candidates)
    }

    private fun isDarkRun(startX: Int, y: Int, black: BooleanArray, width: Int): Boolean =
        startX in 0 until width && black[y * width + startX]

    private fun shiftAndContinue(stateCount: IntArray) {
        stateCount[0] = stateCount[2]
        stateCount[1] = stateCount[3]
        stateCount[2] = stateCount[4]
        stateCount[3] = 1
        stateCount[4] = 0
    }

    private fun foundPatternCross(stateCount: IntArray): Boolean {
        var total = 0
        for (i in 0..4) {
            if (stateCount[i] == 0) return false
            total += stateCount[i]
        }
        if (total < 7) return false
        val moduleSize = total / 7.0
        val maxVariance = moduleSize / 2.0
        return Math.abs(moduleSize - stateCount[0]) < maxVariance &&
            Math.abs(moduleSize - stateCount[1]) < maxVariance &&
            Math.abs(3.0 * moduleSize - stateCount[2]) < 3.0 * maxVariance &&
            Math.abs(moduleSize - stateCount[3]) < maxVariance &&
            Math.abs(moduleSize - stateCount[4]) < maxVariance
    }

    private fun centerFromEnd(stateCount: IntArray, end: Int): Double {
        return (end - stateCount[4] - stateCount[3]) - stateCount[2] / 2.0
    }

    private fun crossCheckVertical(
        black: BooleanArray, width: Int, height: Int,
        startX: Int, centerY: Int, original: IntArray,
        horizontalCenter: Double, horizontalWidth: Int
    ): Finder? {
        val x = startX.coerceIn(0, width - 1)
        if (x !in 0 until width) return null
        val v = IntArray(5)
        var y = centerY
        while (y >= 0 && black[y * width + x]) { v[2]++; y-- }
        while (y >= 0 && !black[y * width + x] && v[1] <= original[1] * 2 + 1) { v[1]++; y-- }
        while (y >= 0 && black[y * width + x] && v[0] <= original[0] * 2 + 1) { v[0]++; y-- }
        if (v[0] > original[0] * 2 + 1 || v[1] > original[1] * 2 + 1) return null

        y = centerY + 1
        while (y < height && black[y * width + x]) { v[2]++; y++ }
        while (y < height && !black[y * width + x] && v[3] <= original[3] * 2 + 1) { v[3]++; y++ }
        while (y < height && black[y * width + x] && v[4] <= original[4] * 2 + 1) { v[4]++; y++ }
        if (v[4] > original[4] * 2 + 1) return null

        if (v[0] == 0 || v[1] == 0 || v[2] == 0 || v[3] == 0 || v[4] == 0) return null
        val total = v.sum()
        if (total < 7) return null
        val unit = total / 7.0
        val tol = unit * 0.75 + 0.5
        val centerTol = unit * 3.0 * 0.75 + 1.5
        if (Math.abs(v[0] - unit) > tol) return null
        if (Math.abs(v[1] - unit) > tol) return null
        if (Math.abs(v[2] - 3 * unit) > centerTol) return null
        if (Math.abs(v[3] - unit) > tol) return null
        if (Math.abs(v[4] - unit) > tol) return null

        val centerYFound = (y - v[4] - v[3]) - v[2] / 2.0
        // Final check: the 7x7 neighbourhood must actually look like a finder.
        // unit is total/7, i.e. the module size in pixels.
        val moduleSize = unit
        // Structural check: the 7x7 footprint must look like a finder pattern.
        // Alignment patterns (5x5, 1:1:1:1:1) fail here.
        if (!looksLikeFinder(black, width, height, horizontalCenter, centerYFound, moduleSize)) return null
        return Finder(horizontalCenter, centerYFound, moduleSize)
    }

    /**
     * Confirms a candidate by sampling its 7x7 finder footprint. Alignment
     * patterns (5x5, 1:1:1:1:1) fail here, which removes most false positives.
     */
    private fun looksLikeFinder(
        black: BooleanArray, width: Int, height: Int, cx: Double, cy: Double, moduleSize: Double
    ): Boolean {
        if (moduleSize < 0.8) return false
        var matches = 0
        var total = 0
        for (dy in -3..3) for (dx in -3..3) {
            val dist = maxOf(Math.abs(dx), Math.abs(dy))
            val expected = dist != 2
            val px = Math.round(cx + dx * moduleSize).toInt()
            val py = Math.round(cy + dy * moduleSize).toInt()
            if (px !in 0 until width || py !in 0 until height) return false
            if (black[py * width + px] == expected) matches++
            total++
        }
        return matches >= total - 6
    }

    private fun mergeCandidates(raw: List<Finder>): List<Finder> {
        val merged = ArrayList<Finder>()
        for (c in raw) {
            var found = false
            for (i in merged.indices) {
                val m = merged[i]
                if (Math.abs(c.x - m.x) <= Math.max(2.0, m.moduleSize) &&
                    Math.abs(c.y - m.y) <= Math.max(2.0, m.moduleSize) &&
                    Math.abs(c.moduleSize - m.moduleSize) <= Math.max(1.0, m.moduleSize * 0.5)
                ) {
                    val n = merged[i]
                    merged[i] = Finder((n.x + c.x) / 2, (n.y + c.y) / 2, (n.moduleSize + c.moduleSize) / 2)
                    found = true
                    break
                }
            }
            if (!found) merged += c
        }
        return merged
    }

    /** Candidate triangles ordered by how QR-like their geometry is. */
    private fun chooseTriples(all: List<Finder>): List<Array<Finder>> {
        val cands = all.take(24)
        if (cands.size < 3) return emptyList()
        val out = ArrayList<Pair<Double, Array<Finder>>>()
        for (i in cands.indices) for (j in i + 1 until cands.size) for (k in j + 1 until cands.size) {
            val a = cands[i]
            val b = cands[j]
            val c = cands[k]
            val sizes = doubleArrayOf(a.moduleSize, b.moduleSize, c.moduleSize)
            val sizeSpread = sizes.max() / sizes.min()
            if (sizeSpread > 1.5) continue
            val d1 = dist(a, b)
            val d2 = dist(b, c)
            val d3 = dist(a, c)
            val sides = doubleArrayOf(d1, d2, d3).sortedArray()
            if (sides[0] < 6.0) continue
            // The two legs of the finder triangle should be similar in length.
            val ratio = sides[1] / sides[0]
            if (ratio > 1.5) continue
            // A right angle is expected at the top-left finder.
            val legSq = sides[0] * sides[0] + sides[1] * sides[1]
            val hypSq = sides[2] * sides[2]
            val rightAngle = Math.abs(hypSq - legSq) / hypSq
            if (rightAngle > 0.25) continue
            out += (sizeSpread * ratio * (1.0 + rightAngle)) to arrayOf(a, b, c)
        }
        return out.sortedBy { it.first }.map { it.second }
    }

    private fun dist(a: Finder, b: Finder): Double = Math.hypot(a.x - b.x, a.y - b.y)

    // -------------------------------------------------------------- decode path

    private fun tryDecode(
        gray: IntArray, black: BooleanArray, width: Int, height: Int, triple: Array<Finder>
    ): Result? {
        // The top-left finder is opposite the longest side of the triangle.
        val f0 = triple[0]
        val f1 = triple[1]
        val f2 = triple[2]
        val d01 = dist(f0, f1)
        val d12 = dist(f1, f2)
        val d02 = dist(f0, f2)
        val tl: Finder
        var p: Finder
        var q: Finder
        if (d12 >= d01 && d12 >= d02) {
            tl = f0; p = f1; q = f2
        } else if (d02 >= d01 && d02 >= d12) {
            tl = f1; p = f0; q = f2
        } else {
            tl = f2; p = f0; q = f1
        }
        // Orient: with y increasing downwards, (TR - TL) x (BL - TL) is positive.
        val cross = (p.x - tl.x) * (q.y - tl.y) - (p.y - tl.y) * (q.x - tl.x)
        val tr: Finder
        val bl: Finder
        if (cross >= 0) { tr = p; bl = q } else { tr = q; bl = p }

        val moduleSize: Double = (tl.moduleSize + tr.moduleSize + bl.moduleSize) / 3.0
        if (moduleSize < 1.0) return null
        val distance: Double = (dist(tl, tr) + dist(tl, bl)) / 2.0
        // dimension = distance / moduleSize + 7 modules, version = (dimension - 17) / 4
        var version: Int = Math.round((distance / moduleSize - 10.0) / 4.0).toInt()
        if (version < 1) version = 1
        if (version > 40) version = 40
        val candidates = intArrayOf(version, version - 1, version + 1, version - 2, version + 2)
        for (v in candidates) {
            if (v < 1 || v > 40) continue
            val dim = 17 + 4 * v
            val sampled = sampleGrid(gray, width, height, tl, tr, bl, dim) ?: continue
            // The three finders do not tell us how the symbol is rotated or
            for (t in 0 until 8) {
                val oriented = orient(sampled, dim, t)
                val parsed = decodeMatrix(oriented, v)
                if (parsed != null) return parsed
            }
        }
        return null
    }

    /** Applies dihedral transform [t] (0..7) to a square module grid. */
    private fun orient(src: BooleanArray, dim: Int, t: Int): BooleanArray {
        if (t == 0) return src
        val out = BooleanArray(dim * dim)
        for (y in 0 until dim) for (x in 0 until dim) {
            // Rotate t/2 times by 90 degrees, then optionally mirror for odd t.
            var sx = x
            var sy = y
            if (t % 2 == 1) sx = dim - 1 - sx
            when (t / 2) {
                0 -> { /* identity */ }
                1 -> { val nx = dim - 1 - sy; val ny = sx; sx = nx; sy = ny }
                2 -> { sx = dim - 1 - sx; sy = dim - 1 - sy }
                else -> { val nx = sy; val ny = dim - 1 - sx; sx = nx; sy = ny }
            }
            out[y * dim + x] = src[sy * dim + sx]
        }
        return out
    }

    /**
     * Local threshold: a pixel is "black" when it is darker than the mean of
     * its immediate neighbourhood. This copes with the blurred edges of a
     * rotated image far better than a fixed threshold.
     */
    private fun adaptiveBlack(gray: IntArray, width: Int, height: Int, x: Int, y: Int): Boolean {
        val r = 1
        var sum = 0
        var count = 0
        for (dy in -r..r) for (dx in -r..r) {
            val px = x + dx
            val py = y + dy
            if (px !in 0 until width || py !in 0 until height) continue
            sum += gray[py * width + px]
            count++
        }
        val mean = sum / count
        val v = gray[y * width + x]
        return v < mean || v < 128 && v <= mean
    }

    /**
     * Samples a [dim] x [dim] module grid using an affine transform derived
     * from the three finder centres, which sit at module coordinates
     * (3.5, 3.5), (dim - 3.5, 3.5) and (3.5, dim - 3.5).
     */
    private fun sampleGrid(
        gray: IntArray, width: Int, height: Int, tl: Finder, tr: Finder, bl: Finder, dim: Int
    ): BooleanArray? {
        val ux = (tr.x - tl.x) / (dim - 7.0)
        val uy = (tr.y - tl.y) / (dim - 7.0)
        val vx = (bl.x - tl.x) / (dim - 7.0)
        val vy = (bl.y - tl.y) / (dim - 7.0)
        val det = ux * vy - uy * vx
        if (Math.abs(det) < 1e-6) return null
        val out = BooleanArray(dim * dim)
        for (y in 0 until dim) {
            for (x in 0 until dim) {
                // Module index k has its centre at k + 0.5; the finder centre
                // is at module 3.5, so sample at (k + 0.5) - 3.5 = k - 3.0.
                val mx = x - 3.0
                val my = y - 3.0
                val px = tl.x + mx * ux + my * vx
                val py = tl.y + mx * uy + my * vy
                val ix = Math.round(px).toInt()
                val iy = Math.round(py).toInt()
                if (ix !in 0 until width || iy !in 0 until height) return null
                out[y * dim + x] = adaptiveBlack(gray, width, height, ix, iy)
            }
        }
        return out
    }

    // ---------------------------------------------------------- matrix decoding

    private fun decodeMatrix(modules: BooleanArray, version: Int): Result? {
        val size = 17 + 4 * version
        if (modules.size != size * size) return null

        // Read and correct the format information (two copies).
        val formatA = readFormat(modules, size, true)
        val formatB = readFormat(modules, size, false)
        val format = correctFormat(formatA) ?: correctFormat(formatB)
        if (format == null) return null
        val ecc = when ((format shr 3) and 3) {
            1 -> QrCode.Ecc.L
            0 -> QrCode.Ecc.M
            3 -> QrCode.Ecc.Q
            else -> QrCode.Ecc.H
        }
        val mask = format and 7

        if (version >= 7) {
            // Version info must agree with the dimension we sampled at.
            val a = readVersionInfo(modules, size, true)
            val b = readVersionInfo(modules, size, false)
            val decoded = correctVersion(a) ?: correctVersion(b)
            if (decoded != null && decoded != version) return null
        }

        // Build the function-pattern mask (same layout the encoder reserves).
        val isFunction = functionMask(version)

        // Read data bits in the zigzag order, unmasking as we go.
        val bits = ArrayList<Boolean>()
        var right = size - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right--
            val rows = if (upward) (size - 1 downTo 0) else (0 until size)
            for (row in rows) {
                for (c in 0..1) {
                    val x = right - c
                    if (isFunction[row * size + x]) continue
                    val bit = modules[row * size + x] xor maskBit(mask, x, row)
                    bits += bit
                }
            }
            upward = !upward
            right -= 2
        }
        val codewordCount = bits.size / 8
        val raw = ByteArray(codewordCount)
        for (i in 0 until codewordCount) {
            var b = 0
            for (j in 0 until 8) if (bits[i * 8 + j]) b = b or (1 shl (7 - j))
            raw[i] = b.toByte()
        }

        val corrected = correctCodewords(raw, version, ecc)
        if (corrected == null) return null
        val text = parseBitStream(corrected, version)
        if (text == null) return null
        return Result(text, version, ecc, mask)
    }

    private fun readFormat(modules: BooleanArray, size: Int, first: Boolean): Int {
        var bits = 0
        if (first) {
            for (i in 0 until 15) {
                val x: Int
                val y: Int
                when (i) {
                    0 -> { x = 8; y = 0 }
                    1 -> { x = 8; y = 1 }
                    2 -> { x = 8; y = 2 }
                    3 -> { x = 8; y = 3 }
                    4 -> { x = 8; y = 4 }
                    5 -> { x = 8; y = 5 }
                    6 -> { x = 8; y = 7 }
                    7 -> { x = 8; y = 8 }
                    8 -> { x = 7; y = 8 }
                    9 -> { x = 5; y = 8 }
                    10 -> { x = 4; y = 8 }
                    11 -> { x = 3; y = 8 }
                    12 -> { x = 2; y = 8 }
                    13 -> { x = 1; y = 8 }
                    else -> { x = 0; y = 8 }
                }
                if (modules[y * size + x]) bits = bits or (1 shl i)
            }
        } else {
            for (i in 0 until 15) {
                val x: Int
                val y: Int
                if (i < 8) {
                    x = size - 1 - i
                    y = 8
                } else {
                    x = 8
                    y = size - 7 + (i - 8)
                }
                if (modules[y * size + x]) bits = bits or (1 shl i)
            }
        }
        return bits
    }

    /** Finds the valid 15-bit format codeword closest to [bits] (within 3 bit errors). */
    private fun correctFormat(bits: Int): Int? {
        var best = -1
        var bestDist = Int.MAX_VALUE
        for (data in 0 until 32) {
            val codeword = encodeFormat(data)
            val d = Integer.bitCount(codeword xor bits)
            if (d < bestDist) {
                bestDist = d
                best = data
            }
        }
        return if (bestDist <= 3) best else null
    }

    private fun encodeFormat(data: Int): Int {
        var rem = data
        for (i in 0 until 10) rem = (rem shl 1) xor (((rem ushr 9) and 1) * 0x537)
        return ((data shl 10) or rem) xor 0x5412
    }

    private fun readVersionInfo(modules: BooleanArray, size: Int, first: Boolean): Int {
        // The encoder writes bit index (i*3 + j) of the 18-bit version field
        // at (i, size-11+j) and its transpose, so reading in that order and
        // assembling MSB-first reconstructs the value.
        var bits = 0
        for (i in 0 until 6) for (j in 0 until 3) {
            val bit = if (first) modules[(size - 11 + j) * size + i] else modules[i * size + (size - 11 + j)]
            bits = (bits shl 1) or (if (bit) 1 else 0)
        }
        return bits
    }

    private fun correctVersion(bits: Int): Int? {
        var best = -1
        var bestDist = Int.MAX_VALUE
        for (v in 7..40) {
            var rem = v
            for (i in 0 until 12) rem = (rem shl 1) xor (((rem ushr 11) and 1) * 0x1F25)
            val codeword = (v shl 12) or rem
            val d = Integer.bitCount(codeword xor bits)
            if (d < bestDist) {
                bestDist = d
                best = v
            }
        }
        return if (bestDist <= 3) best else null
    }

    /** Function-pattern module map, identical to the encoder's reserved mask. */
    private fun functionMask(version: Int): BooleanArray {
        val size = 17 + 4 * version
        val f = BooleanArray(size * size)
        fun mark(x: Int, y: Int) {
            if (x in 0 until size && y in 0 until size) f[y * size + x] = true
        }
        // Finders + separators (three corners).
        for (corner in 0..2) {
            val cx = if (corner == 1) size - 4 else 3
            val cy = if (corner == 2) size - 4 else 3
            for (dy in -4..4) for (dx in -4..4) mark(cx + dx, cy + dy)
        }
        // Timing patterns.
        for (i in 8 until size - 8) {
            mark(i, 6)
            mark(6, i)
        }
        // Alignment patterns.
        val centers = QrCode.alignmentCenters(version)
        for (cy in centers) for (cx in centers) {
            if ((cx == 6 && cy == 6) || (cx == 6 && cy == centers.last()) || (cx == centers.last() && cy == 6)) continue
            for (dy in -2..2) for (dx in -2..2) mark(cx + dx, cy + dy)
        }
        // Format areas.
        for (i in 0..8) {
            if (i != 6) {
                mark(i, 8)
                mark(8, i)
            }
        }
        for (i in 0 until 8) {
            mark(size - 1 - i, 8)
            mark(8, size - 1 - i)
        }
        // Dark module.
        mark(8, size - 8)
        // Version info areas.
        if (version >= 7) {
            for (j in 0 until 6) for (i in 0 until 3) {
                mark(0, size - 11 + j)
            }
            for (i in 0 until 6) for (j in 0 until 3) {
                mark(i, size - 11 + j)
                mark(size - 11 + j, i)
            }
        }
        return f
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

    // -------------------------------------------------------- Reed-Solomon decode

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

    private fun gfDiv(a: Int, b: Int): Int {
        if (b == 0) throw ArithmeticException("divide by zero in GF(256)")
        if (a == 0) return 0
        return GF_EXP[(GF_LOG[a] - GF_LOG[b] + 255) % 255]
    }

    private fun gfPow(a: Int, power: Int): Int {
        if (a == 0) return if (power == 0) 1 else 0
        return GF_EXP[(GF_LOG[a] * power % 255 + 255) % 255]
    }

    /** Corrects one block; returns the data codewords or null when uncorrectable. */
    private fun rsCorrect(block: ByteArray, eccLen: Int): ByteArray? {
        val n = block.size
        val dataLen = n - eccLen
        if (eccLen <= 0 || dataLen <= 0) return block.copyOfRange(0, maxOf(0, dataLen))

        // Syndromes S_i = block(alpha^i) for i in 0..eccLen-1.
        val syndromes = IntArray(eccLen)
        var hasError = false
        for (i in 0 until eccLen) {
            var value = 0
            for (b in block) value = gfMul(value, GF_EXP[i]) xor (b.toInt() and 0xFF)
            syndromes[i] = value
            if (value != 0) hasError = true
        }
        if (!hasError) return block.copyOfRange(0, dataLen)

        // Berlekamp-Massey for the error locator polynomial.
        var lambda = IntArray(1) { 1 }
        var prev = IntArray(1) { 1 }
        var lengthL = 0
        var m = 1
        var b = 1
        for (nIdx in 0 until eccLen) {
            var discrepancy = syndromes[nIdx]
            for (i in 1..lengthL) discrepancy = discrepancy xor gfMul(lambda[i], syndromes[nIdx - i])
            if (discrepancy == 0) {
                m++
                continue
            }
            val t = lambda.copyOf()
            val coef = gfDiv(discrepancy, b)
            val next = if (lambda.size < prev.size + m) lambda.copyOf(prev.size + m) else lambda
            for (i in prev.indices) next[i + m] = next[i + m] xor gfMul(coef, prev[i])
            lambda = next
            if (2 * lengthL <= nIdx) {
                lengthL = nIdx + 1 - lengthL
                prev = t
                b = discrepancy
                m = 1
            } else {
                m++
            }
        }
        // Chien search: find roots of lambda over the field.
        val errorPositions = ArrayList<Int>()
        for (pos in 0 until n) {
            // Evaluate lambda(alpha^-(n-1-pos)) = 0 means an error at that codeword.
            val xInv = GF_EXP[(255 - (n - 1 - pos) % 255) % 255]
            var value = 0
            for (i in lambda.indices.reversed()) value = gfMul(value, xInv) xor lambda[i]
            if (value == 0) errorPositions += pos
        }
        if (errorPositions.size != lengthL) return null

        // Forney: omega(x) = (S(x) * lambda(x)) mod x^eccLen.
        val omega = IntArray(eccLen)
        for (i in 0 until eccLen) {
            var v = 0
            for (j in 0..i) if (j < lambda.size) v = v xor gfMul(lambda[j], syndromes[i - j])
            omega[i] = v
        }
        // Formal derivative of lambda in GF(2^m): keep odd-index terms.
        val fixed = ByteArray(n)
        System.arraycopy(block, 0, fixed, 0, n)
        for (pos in errorPositions) {
            val xInv = GF_EXP[(255 - (n - 1 - pos) % 255) % 255]
            // omega(xInv)
            var omegaVal = 0
            for (i in omega.indices.reversed()) omegaVal = gfMul(omegaVal, xInv) xor omega[i]
            // lambda'(xInv)
            var derivative = 0
            var i = 1
            while (i < lambda.size) {
                derivative = derivative xor gfMul(lambda[i], gfPow(xInv, i - 1))
                i += 2
            }
            if (derivative == 0) return null
            // Forney with first consecutive root exponent b = 0:
            // e = X^(1-b) * omega(X^-1) / lambda'(X^-1), with X = alpha^(n-1-pos).
            val x = GF_EXP[(n - 1 - pos) % 255]
            val magnitude = gfMul(x, gfDiv(omegaVal, derivative))
            fixed[pos] = (fixed[pos].toInt() xor magnitude).toByte()
        }
        // Verify the correction.
        for (i in 0 until eccLen) {
            var value = 0
            for (bb in fixed) value = gfMul(value, GF_EXP[i]) xor (bb.toInt() and 0xFF)
            if (value != 0) return null
        }
        return fixed.copyOfRange(0, dataLen)
    }

    /** De-interleaves and error-corrects the raw codewords for [version] / [ecc]. */
    private fun correctCodewords(raw: ByteArray, version: Int, ecc: QrCode.Ecc): ByteArray? {
        val layout = QrCode.blockLayoutFor(version, ecc) ?: return null
        val blockCount = layout.blocks
        val eccPerBlock = layout.eccPerBlock
        val sizes = layout.groupSizes
        val dataBlocks = Array(blockCount) { ByteArray(sizes[it]) }
        // Data codewords are interleaved column-wise.
        var index = 0
        val maxData = sizes.max()
        for (i in 0 until maxData) {
            for (b in 0 until blockCount) {
                if (i < sizes[b]) {
                    if (index >= raw.size) return null
                    dataBlocks[b][i] = raw[index++]
                }
            }
        }
        val eccBlocks = Array(blockCount) { ByteArray(eccPerBlock) }
        for (i in 0 until eccPerBlock) {
            for (b in 0 until blockCount) {
                if (index >= raw.size) return null
                eccBlocks[b][i] = raw[index++]
            }
        }
        val out = java.io.ByteArrayOutputStream()
        for (b in 0 until blockCount) {
            val block = ByteArray(sizes[b] + eccPerBlock)
            System.arraycopy(dataBlocks[b], 0, block, 0, sizes[b])
            System.arraycopy(eccBlocks[b], 0, block, sizes[b], eccPerBlock)
            val corrected = rsCorrect(block, eccPerBlock) ?: return null
            out.write(corrected)
        }
        return out.toByteArray()
    }

    // ------------------------------------------------------------ bit stream

    private class BitReader(private val data: ByteArray) {
        private var bitPos = 0
        val remaining: Int get() = data.size * 8 - bitPos

        fun read(count: Int): Int? {
            if (count < 0 || count > remaining) return null
            var value = 0
            for (i in 0 until count) {
                val byte = data[bitPos / 8].toInt() and 0xFF
                val bit = (byte ushr (7 - bitPos % 8)) and 1
                value = (value shl 1) or bit
                bitPos++
            }
            return value
        }
    }

    private fun parseBitStream(data: ByteArray, version: Int): String? {
        val reader = BitReader(data)
        val sb = StringBuilder()
        while (reader.remaining >= 4) {
            val mode = reader.read(4) ?: break
            when (mode) {
                0 -> break // terminator
                1 -> { // numeric
                    val countBits = if (version < 10) 10 else if (version < 27) 12 else 14
                    val count = reader.read(countBits) ?: return null
                    var remaining = count
                    while (remaining > 0) {
                        val chunk = minOf(3, remaining)
                        val bits = if (chunk == 3) 10 else if (chunk == 2) 7 else 4
                        val value = reader.read(bits) ?: return null
                        if (value >= pow10(chunk)) return null
                        val text = value.toString().padStart(chunk, '0')
                        sb.append(text)
                        remaining -= chunk
                    }
                }
                2 -> { // alphanumeric
                    val countBits = if (version < 10) 9 else if (version < 27) 11 else 13
                    val count = reader.read(countBits) ?: return null
                    val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ \$%*+-./:"
                    var remaining = count
                    while (remaining > 0) {
                        if (remaining >= 2) {
                            val value = reader.read(11) ?: return null
                            val a = value / 45
                            val b = value % 45
                            if (a >= alphabet.length) return null
                            sb.append(alphabet[a])
                            sb.append(alphabet[b])
                            remaining -= 2
                        } else {
                            val value = reader.read(6) ?: return null
                            if (value >= alphabet.length) return null
                            sb.append(alphabet[value])
                            remaining -= 1
                        }
                    }
                }
                4 -> { // byte
                    val countBits = if (version < 10) 8 else 16
                    val count = reader.read(countBits) ?: return null
                    val bytes = ByteArray(count)
                    for (i in 0 until count) {
                        val b = reader.read(8) ?: return null
                        bytes[i] = b.toByte()
                    }
                    sb.append(String(bytes, Charsets.UTF_8))
                }
                7 -> { // ECI: read and ignore the designator
                    val first = reader.read(8) ?: return null
                    val extra = when {
                        first and 0x80 == 0 -> 0
                        first and 0xC0 == 0x80 -> 1
                        else -> 2
                    }
                    if (extra > 0) reader.read(8 * extra)
                }
                5, 9 -> { /* FNC1 markers: no payload */ }
                else -> return null
            }
        }
        return if (sb.isEmpty()) null else sb.toString()
    }

    private fun pow10(n: Int): Int {
        var v = 1
        repeat(n) { v *= 10 }
        return v
    }
}
