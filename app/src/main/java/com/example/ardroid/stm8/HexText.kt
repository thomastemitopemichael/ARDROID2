package com.example.ardroid.stm8

/** One line of the hex viewer: the address, up to 16 byte values (null = not defined) and the ASCII column. */
data class HexRow(val address: Int, val bytes: List<Int?>, val ascii: String)

/** Parsing and formatting helpers for the hex viewer and editor. */
object HexText {
    /** `"AA BB 0xCC"`, `"aa,bb"` or packed `"aabbcc"`. Null when empty or invalid. */
    fun parseHexBytes(text: String): ByteArray? {
        val tokens = text.trim().split(Regex("[\\s,;]+")).filter { it.isNotEmpty() }.map {
            it.removePrefix("0x").removePrefix("0X")
        }
        if (tokens.isEmpty() || tokens.any { it.isEmpty() }) return null
        val digits: List<String> = if (tokens.size == 1 && tokens[0].length > 2) {
            if (tokens[0].length % 2 != 0) return null
            tokens[0].chunked(2)
        } else {
            tokens
        }
        val out = ByteArray(digits.size)
        for ((i, d) in digits.withIndex()) {
            if (d.length !in 1..2) return null
            out[i] = (d.toIntOrNull(16) ?: return null).toByte()
        }
        return out
    }

    /** `"8000"`, `"0x8000"` or `"$8000"`: always hexadecimal. */
    fun parseAddress(text: String): Int? {
        val t = text.trim().removePrefix("0x").removePrefix("0X").removePrefix("$")
        if (t.isEmpty() || t.length > 6) return null
        return t.toIntOrNull(16)
    }

    fun asciiChar(value: Int): Char = if (value in 0x20..0x7E) value.toChar() else '.'

    fun row(doc: HexDocument, address: Int, bytesPerRow: Int): HexRow {
        val bytes = List(bytesPerRow) { doc.get(address + it) }
        return HexRow(address, bytes, bytes.joinToString("") { if (it == null) " " else asciiChar(it).toString() })
    }

    fun rowStart(address: Int, bytesPerRow: Int): Int = address - Math.floorMod(address, bytesPerRow)

    /**
     * First address >= [from] where [pattern] matches defined bytes; wraps around once. Null if not found.
     */
    fun find(doc: HexDocument, pattern: ByteArray, from: Int): Int? {
        if (pattern.isEmpty()) return null
        val last = doc.end - pattern.size
        fun matchesAt(a: Int): Boolean {
            for (i in pattern.indices) if (doc.get(a + i) != (pattern[i].toInt() and 0xFF)) return false
            return true
        }
        val start = from.coerceIn(doc.base, maxOf(doc.base, last))
        for (a in start..last) if (matchesAt(a)) return a
        for (a in doc.base until minOf(start, last + 1)) if (matchesAt(a)) return a
        return null
    }
}
