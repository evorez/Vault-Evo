package `in`.evorez.vault.app.qr

import `in`.evorez.vault.core.qr.QrDecoder

/**
 * Chooses the QR decoder used on Android.
 *
 * When the app is built with Gradle (CI), `com.google.zxing:core` is on the
 * classpath and ZXing's maintained decoder is preferred — it has years of
 * real-world testing across damaged and rotated captures.  When the class is
 * absent (the dependency-free sandbox build from `scripts/build-apk.sh`), the
 * pure-Kotlin [QrDecoder] is used instead.
 *
 * ZXing is invoked through reflection so that this source compiles and runs
 * identically whether or not the dependency is present; a failure in either
 * path simply falls through to the other.
 */
object QrDecoderBridge {

    private const val ZXING_HINT = "com.google.zxing.DecodeHintType"
    private const val ZXING_TRY_HARDER = "TRY_HARDER"

    /** True when the ZXing classes are available at runtime. */
    val zxingAvailable: Boolean by lazy {
        try {
            Class.forName("com.google.zxing.MultiFormatReader")
            true
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * Decodes a QR code from a luminance image (0 = black, 255 = white).
     * Returns null when neither decoder can read a symbol.
     */
    fun decode(gray: IntArray, width: Int, height: Int): String? {
        if (width < 21 || height < 21 || gray.size < width * height) return null
        if (zxingAvailable) {
            val zxing = try {
                decodeWithZxing(gray, width, height)
            } catch (t: Throwable) {
                // A reflection failure (e.g. a ProGuard-renamed class) must
                // never stop the on-device fallback from decoding.
                null
            }
            if (zxing != null) return zxing
        }
        return try {
            QrDecoder.decode(gray, width, height)?.text
        } catch (t: Throwable) {
            null
        }
    }

    /** Which decoder will be used: "zxing" when the dependency is present. */
    fun activeName(): String = if (zxingAvailable) "zxing" else "builtin" 

    /** Runs ZXing over the luminance array via reflection; null on any failure. */
    private fun decodeWithZxing(gray: IntArray, width: Int, height: Int): String? {
        return try {
            val sourceClass = Class.forName("com.google.zxing.RGBLuminanceSource")
            // ZXing's RGBLuminanceSource accepts a 32-bit ARGB pixel array.
            val pixels = IntArray(width * height) { i ->
                val g = gray[i] and 0xFF
                (0xFF shl 24) or (g shl 16) or (g shl 8) or g
            }
            val source = sourceClass
                .getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, IntArray::class.java)
                .newInstance(width, height, pixels)
            val binarizerClass = Class.forName("com.google.zxing.BinaryBitmap")
            val hybridClass = Class.forName("com.google.zxing.common.HybridBinarizer")
            val binarizer = hybridClass
                .getConstructor(Class.forName("com.google.zxing.LuminanceSource"))
                .newInstance(source)
            val bitmap = binarizerClass
                .getConstructor(Class.forName("com.google.zxing.Binarizer"))
                .newInstance(binarizer)
            val reader = Class.forName("com.google.zxing.qrcode.QRCodeReader").newInstance()
            val hintsClass = Class.forName("com.google.zxing.DecodeHintType")
            val tryHarder = hintsClass.getField(ZXING_TRY_HARDER).get(null)
            // Hashtable implements Map, which is what decode(BinaryBitmap, Map) takes.
            val hintsMap = java.util.Hashtable<Any, Any>()
            hintsMap[tryHarder] = java.lang.Boolean.TRUE
            val result = reader.javaClass
                .getMethod("decode", Class.forName("com.google.zxing.BinaryBitmap"), java.util.Map::class.java)
                .invoke(reader, bitmap, hintsMap) ?: return null
            val text = result.javaClass.getMethod("getText").invoke(result) as? String
            runCatching { reader.javaClass.getMethod("reset").invoke(reader) }
            text
        } catch (t: Throwable) {
            null
        }
    }
}
