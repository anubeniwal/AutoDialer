package com.myapps.autodialer

/** Turns pasted text or CSV files into a list of names + numbers. */
object NumberParser {
    data class Entry(val name: String, val number: String, val notes: String = "")

    private val numberRegex = Regex("""\+?\d[\d\s\-().]{4,}\d""")

    fun clean(raw: String): String {
        val t = raw.trim()
        val digits = t.filter { it.isDigit() }
        return if (t.startsWith("+")) "+$digits" else digits
    }

    fun isValid(number: String): Boolean = number.count { it.isDigit() } in 6..15

    /**
     * Accepts things like:
     *   9876543210
     *   Ravi, 9876543210
     *   +91 98765 43210 Priya
     *   9876543210, 9123456789, 9000000000
     */
    fun parseText(text: String): List<Entry> {
        val out = mutableListOf<Entry>()
        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val matches = numberRegex.findAll(line).toList()
            if (matches.isEmpty()) continue
            if (matches.size == 1) {
                val num = clean(matches[0].value)
                if (isValid(num)) {
                    val name = line.removeRange(matches[0].range)
                        .trim(' ', ',', ';', ':', '-', '\t', '|')
                    out.add(Entry(name, num))
                } else {
                    // Probably several numbers separated only by spaces
                    line.split(Regex("""\s+"""))
                        .map { clean(it) }
                        .filter { isValid(it) }
                        .forEach { out.add(Entry("", it)) }
                }
            } else {
                matches.map { clean(it.value) }
                    .filter { isValid(it) }
                    .forEach { out.add(Entry("", it)) }
            }
        }
        return out
    }

    /**
     * Reads a CSV file (save Excel sheets as "CSV"). Finds the phone column
     * automatically; the first other column becomes the name, the rest become notes.
     */
    fun parseCsv(text: String): List<Entry> {
        val lines = text.lines()
            .map { it.trim().removePrefix("\uFEFF") }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()

        val delimiter = listOf(',', ';', '\t')
            .maxByOrNull { d -> lines.first().count { it == d } } ?: ','

        val out = mutableListOf<Entry>()
        for (line in lines) {
            val fields = splitCsvLine(line, delimiter).map { it.trim() }
            val numberIdx = fields.indices.filter { i ->
                val f = fields[i]
                f.none { it.isLetter() } && isValid(clean(f))
            }
            if (numberIdx.isEmpty()) continue // header row or empty row

            val others = fields.filterIndexed { i, f -> i !in numberIdx && f.isNotBlank() }
            if (numberIdx.size > 1 && others.isEmpty()) {
                numberIdx.forEach { out.add(Entry("", clean(fields[it]))) }
            } else {
                out.add(
                    Entry(
                        name = others.getOrElse(0) { "" },
                        number = clean(fields[numberIdx.first()]),
                        notes = others.drop(1).joinToString(" • ")
                    )
                )
            }
        }
        return out
    }

    private fun splitCsvLine(line: String, d: Char): List<String> {
        val result = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && inQuotes && i + 1 < line.length && line[i + 1] == '"' -> {
                    sb.append('"'); i++
                }
                ch == '"' -> inQuotes = !inQuotes
                ch == d && !inQuotes -> {
                    result.add(sb.toString()); sb.clear()
                }
                else -> sb.append(ch)
            }
            i++
        }
        result.add(sb.toString())
        return result
    }
}
