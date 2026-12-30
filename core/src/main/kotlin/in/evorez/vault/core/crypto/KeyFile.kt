package `in`.evorez.vault.core.crypto

import `in`.evorez.vault.core.util.Bytes
import java.io.ByteArrayOutputStream

/**
 * Parses key-file material supplied by the user.
 *
 * Two shapes are accepted:
 *  1. A KeePass-style XML key file containing a base64 `<Data>` element.
 *  2. Any other file, whose raw bytes are used directly.
 *
 * The returned material is always what gets hashed into the composite key.
 */
object KeyFile {

    class InvalidKeyFile(message: String) : Exception(message)

    fun extractMaterial(fileBytes: ByteArray): ByteArray {
        require(fileBytes.isNotEmpty()) { "key file is empty" }
        val text = String(fileBytes, Charsets.UTF_8)
        return if (text.trimStart().startsWith("<")) {
            parseXml(text)
        } else {
            fileBytes
        }
    }

    private fun parseXml(xml: String): ByteArray {
        val dataTag = Regex("<Data[^>]*>([\\s\\S]*?)</Data>", RegexOption.IGNORE_CASE)
        val match = dataTag.find(xml) ?: throw InvalidKeyFile("key file XML has no <Data> element")
        val base64 = match.groupValues[1].filter { !it.isWhitespace() }
        if (base64.isEmpty()) throw InvalidKeyFile("key file <Data> element is empty")
        return try {
            Bytes.base64Decode(base64)
        } catch (t: Throwable) {
            throw InvalidKeyFile("key file <Data> is not valid base64")
        }
    }

    /**
     * Generates a new random 32-byte key file and serialises it in the
     * KeePass-compatible XML shape so it can be used by other tools.
     */
    fun generateXmlKeyFile(): ByteArray {
        val data = Bytes.base64Encode(Crypto.newSalt() + Crypto.newSalt())
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<KeyFile>\n")
            append("  <Meta>\n")
            append("    <Version>2.0</Version>\n")
            append("  </Meta>\n")
            append("  <Data>")
            append(data)
            append("</Data>\n")
            append("</KeyFile>\n")
        }
        return xml.toByteArray(Charsets.UTF_8)
    }

    /** Reads a key file from a path; used by the Android layer. */
    fun readMaterial(path: String): ByteArray =
        extractMaterial(java.io.File(path).readBytes())

    fun readMaterial(bytes: ByteArray): ByteArray = extractMaterial(bytes)
}

/** Small helper so the Android layer never has to touch streams directly. */
fun ByteArray.toUtf8String(): String = String(this, Charsets.UTF_8)

fun readAllBytes(path: String): ByteArray = java.io.File(path).readBytes()

fun ByteArrayOutputStream.writeUtf8(text: String) {
    write(text.toByteArray(Charsets.UTF_8))
}
