package `in`.evorez.vault.core.json

/**
 * Minimal, dependency-free JSON reader/writer.
 *
 * The vault payload is JSON so that it stays inspectable and so that imports
 * from other products (which almost universally speak JSON or CSV) can be
 * mapped without pulling in a serialisation framework.  Supporting types are
 * [Map], [List], [String], [Long], [Double], [Boolean] and `null`.
 */
object Json {

    // ------------------------------------------------------------------ write

    fun write(value: Any?): String {
        val sb = StringBuilder()
        writeValue(sb, value)
        return sb.toString()
    }

    private fun writeValue(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is String -> writeString(sb, value)
            is Boolean -> sb.append(if (value) "true" else "false")
            is Int, is Long, is Short, is Byte -> sb.append(value.toString())
            is Double -> {
                if (value.isNaN() || value.isInfinite()) {
                    throw IllegalArgumentException("cannot serialise non-finite double")
                }
                sb.append(value.toString())
            }
            is Float -> writeValue(sb, value.toDouble())
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k.toString())
                    sb.append(':')
                    writeValue(sb, v)
                }
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                var first = true
                for (v in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeValue(sb, v)
                }
                sb.append(']')
            }
            is ByteArray -> writeString(sb, `in`.evorez.vault.core.util.Bytes.base64Encode(value))
            else -> throw IllegalArgumentException("cannot serialise ${value::class.java.name}")
        }
    }

    private fun writeString(sb: StringBuilder, text: String) {
        sb.append('"')
        for (c in text) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') {
                    sb.append("\\u")
                    sb.append(c.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
    }

    // ------------------------------------------------------------------ read

    class JsonException(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.parseValue()
        parser.skipWhitespace()
        if (!parser.atEnd()) throw JsonException("trailing content at index ${parser.pos}")
        return value
    }

    fun parseObject(text: String): Map<String, Any?> {
        val v = parse(text)
        @Suppress("UNCHECKED_CAST")
        return v as? Map<String, Any?> ?: throw JsonException("expected a JSON object")
    }

    private class Parser(private val text: String) {
        var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipWhitespace()
            if (atEnd()) throw JsonException("unexpected end of input")
            return when (val c = text[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            expect('{')
            skipWhitespace()
            if (peek() == '}') { pos++; return out }
            while (true) {
                skipWhitespace()
                if (peek() != '"') throw JsonException("expected object key at $pos")
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                out[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> { pos++; continue }
                    '}' -> { pos++; return out }
                    else -> throw JsonException("expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            val out = ArrayList<Any?>()
            expect('[')
            skipWhitespace()
            if (peek() == ']') { pos++; return out }
            while (true) {
                out.add(parseValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> { pos++; continue }
                    ']' -> { pos++; return out }
                    else -> throw JsonException("expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) throw JsonException("unterminated string")
                when (val c = text[pos++]) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (atEnd()) throw JsonException("unterminated escape")
                        when (val e = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            '\u000C' -> sb.append('\u000C')
                            'u' -> {
                                if (pos + 4 > text.length) throw JsonException("bad unicode escape")
                                val hex = text.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toInt(16).toChar())
                            }
                            else -> throw JsonException("bad escape '\\$e'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun parseLiteral(literal: String, value: Any?): Any? {
            if (pos + literal.length > text.length) throw JsonException("bad literal")
            val got = text.substring(pos, pos + literal.length)
            if (got != literal) throw JsonException("bad literal '$got'")
            pos += literal.length
            return value
        }

        private fun parseNumber(): Any {
            val start = pos
            if (peek() == '-') pos++
            while (!atEnd() && text[pos].isDigit()) pos++
            var isDouble = false
            if (!atEnd() && text[pos] == '.') {
                isDouble = true
                pos++
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            if (!atEnd() && (text[pos] == 'e' || text[pos] == 'E')) {
                isDouble = true
                pos++
                if (!atEnd() && (text[pos] == '+' || text[pos] == '-')) pos++
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            if (pos == start) throw JsonException("unexpected character at $pos")
            val token = text.substring(start, pos)
            return if (isDouble) token.toDouble() else {
                token.toLongOrNull() ?: token.toDouble()
            }
        }

        private fun peek(): Char {
            if (atEnd()) throw JsonException("unexpected end of input")
            return text[pos]
        }

        private fun expect(c: Char) {
            if (atEnd() || text[pos] != c) throw JsonException("expected '$c' at $pos")
            pos++
        }
    }

}

// -------------------------------------------------------------- accessors

fun Map<String, Any?>.str(key: String): String? = this[key] as? String
fun Map<String, Any?>.int(key: String): Long? = when (val v = this[key]) {
    is Long -> v
    is Double -> v.toLong()
    is String -> v.toLongOrNull()
    else -> null
}
fun Map<String, Any?>.bool(key: String): Boolean? = this[key] as? Boolean
fun Map<String, Any?>.list(key: String): List<Any?>? = this[key] as? List<Any?>
@Suppress("UNCHECKED_CAST")
fun Map<String, Any?>.obj(key: String): Map<String, Any?>? = this[key] as? Map<String, Any?>
