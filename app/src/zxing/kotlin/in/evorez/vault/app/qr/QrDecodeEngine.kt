package `in`.evorez.vault.app.qr

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * The QR decode engine compiled into the Gradle (CI) build.
 *
 * This source set is only added to the build when the `com.google.zxing:core`
 * dependency is on the classpath, so the calls below are direct, type-checked
 * API usage — no reflection. The sandbox build (scripts/build-apk.sh, which
 * cannot reach Maven) uses `app/src/builtin/.../QrDecodeEngine.kt` instead,
 * which delegates to the project's pure-Kotlin decoder. Both expose the exact
 * same `QrDecodeEngine.decode(...)` entry point.
 */
object QrDecodeEngine {

    /** True: this build links the maintained ZXing decoder. */
    val isZxing: Boolean = true

    /** Human-readable engine name, used by the diagnostics screen. */
    val name: String = "zxing-3.5.3"

    private val hints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.TRY_HARDER to java.lang.Boolean.TRUE,
        DecodeHintType.CHARACTER_SET to "UTF-8"
    )

    fun decode(gray: IntArray, width: Int, height: Int): String? {
        if (width < 21 || height < 21 || gray.size < width * height) return null
        // Primary pass: hybrid binarizer on the frame as received.
        decodeWith(gray, width, height, hybrid = true, pad = 0)?.let { return it }
        // ZXing's detector estimates the module size from the finder patterns;
        // when the image is an exact multiple of the module size (e.g. a clean,
        // perfectly scaled screenshot) that estimate can land on a boundary and
        // the sampled grid comes out one version too small. A global histogram
        // binarizer, and then a few non-multiple paddings, break that tie.
        decodeWith(gray, width, height, hybrid = false, pad = 0)?.let { return it }
        for (pad in intArrayOf(8, 16, 20)) {
            decodeWith(gray, width, height, hybrid = true, pad = pad)?.let { return it }
        }
        return null
    }

    private fun decodeWith(gray: IntArray, width: Int, height: Int, hybrid: Boolean, pad: Int): String? {
        val w = width + 2 * pad
        val h = height + 2 * pad
        val pixels = IntArray(w * h) { i ->
            val x = i % w - pad
            val y = i / w - pad
            val g = if (x in 0 until width && y in 0 until height) gray[y * width + x] and 0xFF else 0xFF
            (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        return try {
            val source = RGBLuminanceSource(w, h, pixels)
            val bitmap = BinaryBitmap(if (hybrid) HybridBinarizer(source) else GlobalHistogramBinarizer(source))
            val reader = QRCodeReader()
            try {
                reader.decode(bitmap, hints).text
            } finally {
                reader.reset()
            }
        } catch (t: Throwable) {
            null
        }
    }
}
