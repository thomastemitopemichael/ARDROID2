package com.example.ardroid.compiler

/** Pure parsers and formatters for the build size report (GNU `size` and `nm -S --size-sort`). Unit tested. */
data class Ch32vSize(val text: Long, val data: Long, val bss: Long) {
    val flash: Long get() = text + data
    val ram: Long get() = data + bss
}

data class Ch32vSymbol(val name: String, val size: Long, val type: Char)

object Ch32vReport {
    /** Reads the Berkeley format: header line, then "text data bss dec hex filename". */
    fun parseSize(output: String): Ch32vSize? {
        for (raw in output.lineSequence()) {
            val p = raw.trim().split(Regex("\\s+"))
            if (p.size >= 4 && p.take(3).all { it.toLongOrNull() != null }) {
                return Ch32vSize(p[0].toLong(), p[1].toLong(), p[2].toLong())
            }
        }
        return null
    }

    /** Reads `nm -S` lines "address size type name" (hex) and returns the biggest [limit] code/data symbols. */
    fun parseSymbols(output: String, limit: Int = 10): List<Ch32vSymbol> = output.lineSequence().mapNotNull { raw ->
        val p = raw.trim().split(Regex("\\s+"), limit = 4)
        if (p.size < 4 || p[2].length != 1) return@mapNotNull null
        val size = p[1].toLongOrNull(16) ?: return@mapNotNull null
        if (size <= 0L || p[2][0].lowercaseChar() !in "tdbrw") return@mapNotNull null
        Ch32vSymbol(p[3], size, p[2][0])
    }.sortedByDescending { it.size }.take(limit).toList()

    private fun pct(used: Long, total: Long): String = if (total <= 0) "?" else "%.1f%%".format(used * 100.0 / total)

    fun summary(size: Ch32vSize, flashBytes: Long, ramBytes: Long): List<String> = buildList {
        add("[SIZE] Flash: ${size.flash} of $flashBytes bytes (${pct(size.flash, flashBytes)})  (code ${size.text}, data ${size.data})")
        add("[SIZE] RAM:   ${size.ram} of $ramBytes bytes (${pct(size.ram, ramBytes)})  (data ${size.data}, bss ${size.bss})")
        if (size.flash > flashBytes) add("[WARN] The program is ${size.flash - flashBytes} bytes too big for the flash.")
        if (size.ram > ramBytes) add("[WARN] Static RAM use is ${size.ram - ramBytes} bytes over the chip's RAM.")
        else if (ramBytes > 0 && size.ram * 100 > ramBytes * 90) add("[WARN] RAM is over 90% full; the stack needs room too.")
    }

    fun symbolLines(symbols: List<Ch32vSymbol>): List<String> =
        if (symbols.isEmpty()) emptyList()
        else listOf("[SIZE] Biggest symbols:") + symbols.map { "[SIZE]   %6d  %s %s".format(it.size, it.type, it.name) }
}
