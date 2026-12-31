package `in`.evorez.vault.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import `in`.evorez.vault.app.qr.QrDecodeEngine
import `in`.evorez.vault.core.qr.QrCode

/**
 * Exercises the QR decode engine that is actually compiled into the build.
 *
 * In the Gradle/CI build that engine is the maintained ZXing decoder, so these
 * tests are dependency-backed: they render a matrix with the project encoder,
 * convert it to a luminance array the way a camera frame arrives, and decode it
 * through ZXing. In the sandbox build the same tests run against the builtin
 * pure-Kotlin engine. `QrDecodeEngine.isZxing` asserts which one was under test
 * so a green run can never be mistaken for a different engine.
 */
class QrDecodeEngineTests {

    private fun render(text: String, ecc: QrCode.Ecc, scale: Int, quiet: Int): Triple<IntArray, Int, Int> {
        val m = QrCode.encode(text, ecc)
        val n = m.size
        val w = (n + 2 * quiet) * scale
        val h = w
        val g = IntArray(w * h) { 255 }
        for (y in 0 until n) for (x in 0 until n) {
            if (!m[x, y]) continue
            for (dy in 0 until scale) for (dx in 0 until scale) {
                val px = (x + quiet) * scale + dx
                val py = (y + quiet) * scale + dy
                g[py * w + px] = 0
            }
        }
        return Triple(g, w, h)
    }

    @Test
    fun `engine reports which implementation is linked`() {
        // CI build (Gradle + zxing-core) => true; sandbox build => false.
        println("QrDecodeEngine = ${QrDecodeEngine.name} (zxing=${QrDecodeEngine.isZxing})")
        assertTrue(
            "engine name should identify the implementation",
            QrDecodeEngine.name == "zxing-3.5.3" || QrDecodeEngine.name == "builtin-qr"
        )
        assertEquals(QrDecodeEngine.isZxing, QrDecodeEngine.name == "zxing-3.5.3")
    }

    @Test
    fun `an otpauth URI round-trips through the linked engine`() {
        val uri = "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"
        val (g, w, h) = render(uri, QrCode.Ecc.M, 4, 4)
        val decoded = QrDecodeEngine.decode(g, w, h)
        assertNotNull("decoded text", decoded)
        assertEquals(uri, decoded)
    }

    @Test
    fun `every ECC level decodes`() {
        for (ecc in listOf(QrCode.Ecc.L, QrCode.Ecc.M, QrCode.Ecc.Q, QrCode.Ecc.H)) {
            val text = "EVRX-${ecc.name}-98765"
            val (g, w, h) = render(text, ecc, 4, 4)
            assertEquals("ecc ${ecc.name}", text, QrDecodeEngine.decode(g, w, h))
        }
    }

    @Test
    fun `dense symbols (versions 5 to 9) decode through the linked engine`() {
        for (len in intArrayOf(80, 140, 220, 320, 420)) {
            val text = "x".repeat(len)
            val (g, w, h) = render(text, QrCode.Ecc.M, 4, 4)
            assertEquals("length $len", text, QrDecodeEngine.decode(g, w, h))
        }
    }

    @Test
    fun `scales and quiet zones decode`() {
        val text = "otpauth://totp/Acme:bob?secret=KRSXG5CTMVRXEZLU&issuer=Acme"
        for (scale in intArrayOf(2, 3, 4, 6)) {
            for (quiet in intArrayOf(2, 4)) {
                val (g, w, h) = render(text, QrCode.Ecc.M, scale, quiet)
                assertEquals("scale=$scale quiet=$quiet", text, QrDecodeEngine.decode(g, w, h))
            }
        }
    }

    @Test
    fun `a rotated symbol still decodes`() {
        val text = "otpauth://totp/Rot:bob?secret=JBSWY3DPEHPK3PXP"
        val (g0, w0, h0) = render(text, QrCode.Ecc.M, 4, 4)
        // rotate 90 degrees
        val rot = IntArray(w0 * h0)
        for (y in 0 until w0) for (x in 0 until w0) rot[x * w0 + (w0 - 1 - y)] = g0[y * w0 + x]
        assertEquals(text, QrDecodeEngine.decode(rot, w0, h0))
    }

    @Test
    fun `a blank or noisy image yields null, never a guess`() {
        val w = 96
        assertNull(QrDecodeEngine.decode(IntArray(w * w) { 255 }, w, w))
        assertNull(QrDecodeEngine.decode(IntArray(w * w) { i -> if ((i * 2654435761L) % 5 < 2) 0 else 255 }, w, w))
        assertNull(QrDecodeEngine.decode(IntArray(4), 2, 2))
        assertNull(QrDecodeEngine.decode(IntArray(0), 0, 0))
    }

    @Test
    fun `a damaged symbol is recovered by error correction`() {
        val text = "otpauth://totp/Repair:bob?secret=JBSWY3DPEHPK3PXP&issuer=Repair"
        val (g0, w0, h0) = render(text, QrCode.Ecc.H, 4, 4)
        val g = g0.copyOf()
        val bx = w0 / 2
        val by = h0 / 2
        for (y in -3..3) for (x in -3..3) {
            g[(by + y) * w0 + (bx + x)] = if (g[(by + y) * w0 + (bx + x)] == 0) 255 else 0
        }
        assertEquals(text, QrDecodeEngine.decode(g, w0, h0))
    }
    @Test
    fun `a clean integer-scaled symbol still decodes (detector sampling regression)`() {
        // ZXing's detector can land one version too small when the image is an
        // exact multiple of the module size. This exact fixture (v2, ECC H,
        // scale 4, quiet zone 4) used to raise ChecksumException; the engine's
        // binarizer/padding fallback ladder must recover it.
        val text = "EVRX-H-98765"
        val (g, w, h) = render(text, QrCode.Ecc.H, 4, 4)
        assertEquals(text, QrDecodeEngine.decode(g, w, h))
    }
}
