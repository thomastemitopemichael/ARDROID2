package com.example.ardroid.stm8

/** Address-to-name lookup built from an SDCC .map file; used by the debugger to label the PC and breakpoints. */
class SymbolTable(symbols: List<MapSymbol>) {
    private val sorted = symbols.filter { it.name.isNotBlank() }.sortedBy { it.address }

    val isEmpty: Boolean get() = sorted.isEmpty()

    /** "main+0x12" for the nearest symbol at or below [address] (within [maxOffset] bytes), else null. */
    fun describe(address: Int, maxOffset: Int = 0x400): String? {
        if (sorted.isEmpty()) return null
        var lo = 0; var hi = sorted.size - 1; var best = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid].address <= address) { best = mid; lo = mid + 1 } else hi = mid - 1
        }
        if (best < 0) return null
        // Several symbols can share an address; prefer the one that is not an assembler-local label.
        var i = best
        while (i > 0 && sorted[i - 1].address == sorted[best].address) i--
        val pick = (i..best).map { sorted[it] }.firstOrNull { !it.name.startsWith("00") && !it.name.startsWith("__") } ?: sorted[best]
        val off = address - pick.address
        if (off > maxOffset) return null
        val name = pick.name.removePrefix("_")
        return if (off == 0) name else "$name+0x%X".format(off)
    }

    /** Address of a symbol by name (with or without SDCC's leading underscore), or null. */
    fun addressOf(name: String): Int? {
        val n = name.trim()
        return sorted.firstOrNull { it.name == n || it.name == "_$n" }?.address
    }

    companion object {
        fun fromMapText(text: String): SymbolTable = SymbolTable(MapParser.parse(text).symbols)
    }
}
