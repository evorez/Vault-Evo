package `in`.evorez.vault.app.qr

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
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

    fun decode(gray: IntArray, width: Int, height: Int): String? {
        if (width < 21 || height < 21 || gray.size < width * height) return null
        return try {
            val pixels = IntArray(width * height) { i ->
                val g = gray[i] and 0xFF
                (0xFF shl 24) or (g shl 16) or (g shl 8) or g
            }
            val source = RGBLuminanceSource(width, height, pixels)
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val hints = mapOf(
                DecodeHintType.TRY_HARDER to java.lang.Boolean.TRUE,
                DecodeHintType.CHARACTER_SET to "UTF-8"
            )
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
