package `in`.evorez.vault.app.qr

import `in`.evorez.vault.core.qr.QrDecoder

/**
 * The QR decode engine compiled into the dependency-free sandbox build
 * (scripts/build-apk.sh).  It delegates to the project's pure-Kotlin decoder.
 * The Gradle (CI) build uses `app/src/zxing/.../QrDecodeEngine.kt` instead;
 * both expose the same `QrDecodeEngine.decode(...)` entry point.
 */
object QrDecodeEngine {

    /** False: this build does not link the ZXing decoder. */
    val isZxing: Boolean = false

    /** Human-readable engine name, used by the diagnostics screen. */
    val name: String = "builtin-qr"

    fun decode(gray: IntArray, width: Int, height: Int): String? {
        return try {
            QrDecoder.decode(gray, width, height)?.text
        } catch (t: Throwable) {
            null
        }
    }
}
