package com.example.ardroid.stm8

data class DiffRange(val start: Int, val length: Int) {
    val end: Int get() = start + length
}

data class DiffResult(val ranges: List<DiffRange>, val differingBytes: Int, val comparedBytes: Int) {
    val identical: Boolean get() = differingBytes == 0
}

object HexDiff {
    /**
     * Compares two documents byte by byte over the union of their windows. A byte that is not defined counts as
     * [erased] (0x00 for STM8 flash, which is what the programmer pads with); pass null to treat "not defined"
     * as its own value, so defined-vs-undefined is a difference.
     * Result ranges are runs of consecutive differing addresses.
     */
    fun compare(a: HexDocument, b: HexDocument, erased: Int? = 0x00): DiffResult {
        val lo = minOf(a.base, b.base)
        val hi = maxOf(a.end, b.end)
        val ranges = ArrayList<DiffRange>()
        var diffs = 0
        var runStart = -1
        for (addr in lo until hi) {
            val va = a.get(addr) ?: erased
            val vb = b.get(addr) ?: erased
            val differs = va != vb
            if (differs) {
                diffs++
                if (runStart < 0) runStart = addr
            } else if (runStart >= 0) {
                ranges.add(DiffRange(runStart, addr - runStart))
                runStart = -1
            }
        }
        if (runStart >= 0) ranges.add(DiffRange(runStart, hi - runStart))
        return DiffResult(ranges, diffs, hi - lo)
    }

    /** Set of differing addresses, for highlighting rows in the viewer. */
    fun differingAddresses(a: HexDocument, b: HexDocument, erased: Int? = 0x00): Set<Int> {
        val out = HashSet<Int>()
        for (r in compare(a, b, erased).ranges) for (x in r.start until r.end) out.add(x)
        return out
    }
}
