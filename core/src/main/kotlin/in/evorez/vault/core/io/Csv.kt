package `in`.evorez.vault.core.io

/**
 * RFC 4180 CSV reader/writer.
 *
 * Written by hand for two reasons: the import path must be able to explain
 * malformed input instead of silently producing garbage, and a hand-written
 * parser has no transitive dependency footprint (no third-party CSV library
 * parsing users' plaintext passwords).
 */
object Csv {

    /** Hard limits so a hostile or corrupt file cannot exhaust memory. */
    const val MAX_FILE_BYTES = 32 * 1024 * 1024
    const val MAX_RECORDS = 200_000
    const val MAX_FIELD_CHARS = 1_000_000

    data class Table(val header: List<String>, val rows: List<List<String>>) {
        /**
         * Resolves a column by any of the accepted names, ignoring case,
         * surrounding whitespace and punctuation.
         */
        fun column(vararg names: String): Int {
            for (name in names) {
                val wanted = normalise(name)
                for ((i, h) in header.withIndex()) if (normalise(h) == wanted) return i
            }
            return -1
        }

        fun cell(row: List<String>, index: Int): String =
            if (index in row.indices) row[index].trim() else ""

        private fun normalise(s: String): String =
            s.lowercase().replace(" ", "").replace("_", "").replace("-", "")
    }

    class CsvException(message: String) : Exception(message)

    fun parse(text: String): Table {
        if (text.length > MAX_FILE_CHARS) throw CsvException("CSV file is too large to import")
        // Strip a UTF-8 BOM if present (Excel and Google Sheets both emit one).
        val src = if (text.isNotEmpty() && text[0] == '\uFEFF') text.substring(1) else text
        val records = ArrayList<List<String>>()
        var fields = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        var fieldCount = 0
        val delimiter = detectDelimiter(src)

        fun endField() {
            if (field.length > MAX_FIELD_CHARS) throw CsvException("a CSV field is implausibly large")
            fields.add(field.toString())
            field.setLength(0)
            fieldCount++
        }

        fun endRecord() {
            endField()
            // Ignore fully empty trailing lines.
            if (!(fields.size == 1 && fields[0].isEmpty())) {
                records.add(fields)
                if (records.size > MAX_RECORDS) throw CsvException("CSV file has too many rows")
            }
            fields = ArrayList()
        }

        while (i < src.length) {
            val ch = src[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < src.length && src[i + 1] == '"') {
                        field.append('"')
                        i += 2
                        continue
                    }
                    inQuotes = false
                    i++
                    continue
                }
                field.append(ch)
                i++
                continue
            }
            when (ch) {
                '"' -> {
                    if (field.isEmpty()) inQuotes = true else field.append(ch)
                    i++
                }
                delimiter -> {
                    endField()
                    i++
                }
                '\r' -> {
                    if (i + 1 < src.length && src[i + 1] == '\n') i++
                    endRecord()
                    i++
                }
                '\n' -> {
                    endRecord()
                    i++
                }
                else -> {
                    field.append(ch)
                    i++
                }
            }
        }
        if (inQuotes) throw CsvException("unterminated quoted field (the file looks truncated)")
        if (field.isNotEmpty() || fields.isNotEmpty()) endRecord()
        if (records.isEmpty()) return Table(emptyList(), emptyList())
        return Table(records.first(), records.drop(1))
    }

    private const val MAX_FILE_CHARS = MAX_FILE_BYTES

    /** Picks comma or semicolon (European exports) from the header line. */
    private fun detectDelimiter(text: String): Char {
        val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return ','
        val commas = firstLine.count { it == ',' }
        val semis = firstLine.count { it == ';' }
        val tabs = firstLine.count { it == '\t' }
        return when {
            tabs > commas && tabs > semis -> '\t'
            semis > commas -> ';'
            else -> ','
        }
    }

    fun write(rows: List<List<String>>): String {
        val sb = StringBuilder()
        for (row in rows) {
            for ((i, cell) in row.withIndex()) {
                if (i > 0) sb.append(',')
                sb.append(escape(cell))
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun escape(cell: String): String {
        val needsQuote = cell.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        if (!needsQuote) return cell
        return "\"" + cell.replace("\"", "\"\"") + "\""
    }

    /**
     * Neutralises spreadsheet formula injection: a cell that starts with = + -
     * or @ is prefixed with an apostrophe so a CSV opened in Excel or Sheets
     * cannot execute as a formula.  Used only on *export* of untrusted titles.
     */
    fun guardFormula(cell: String): String {
        if (cell.isEmpty()) return cell
        return if (cell[0] == '=' || cell[0] == '+' || cell[0] == '-' || cell[0] == '@') "'$cell" else cell
    }
}
