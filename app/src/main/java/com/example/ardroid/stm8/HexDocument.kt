package com.example.ardroid.stm8

/**
 * A fixed window of memory [base, base + size) in which every byte is either defined (present in the file or read
 * from the chip) or not. Immutable: every edit returns a new document, which makes undo trivial.
 */
class HexDocument private constructor(
    val base: Int,
    private val data: ByteArray,
    private val defined: BooleanArray,
) {
    val size: Int get() = data.size
    val end: Int get() = base + data.size
    val definedCount: Int get() = defined.count { it }

    fun contains(address: Int): Boolean = address >= base && address < end

    fun isDefined(address: Int): Boolean = contains(address) && defined[address - base]

    /** The byte at [address] (0..255), or null when it is outside the window or not defined. */
    fun get(address: Int): Int? = if (isDefined(address)) data[address - base].toInt() and 0xFF else null

    fun lowestDefined(): Int? = defined.indexOfFirst { it }.takeIf { it >= 0 }?.let { base + it }
    fun highestDefined(): Int? = defined.indexOfLast { it }.takeIf { it >= 0 }?.let { base + it }

    fun withByte(address: Int, value: Int): HexDocument = withBytes(address, byteArrayOf(value.toByte()))

    /** Overwrites bytes starting at [address]; they become defined. Throws if the patch leaves the window. */
    fun withBytes(address: Int, bytes: ByteArray): HexDocument {
        require(bytes.isNotEmpty()) { "nothing to write" }
        require(address >= base && address + bytes.size <= end) {
            "0x%X..0x%X is outside the window 0x%X..0x%X".format(address, address + bytes.size - 1, base, end - 1)
        }
        val d = data.copyOf()
        val f = defined.copyOf()
        System.arraycopy(bytes, 0, d, address - base, bytes.size)
        for (i in bytes.indices) f[address - base + i] = true
        return HexDocument(base, d, f)
    }

    /** Same window, only the bytes [from, to) kept. Used when a hex file has more than one region. */
    fun slice(from: Int, to: Int): HexDocument {
        val d = ByteArray(data.size)
        val f = BooleanArray(data.size)
        for (a in maxOf(from, base) until minOf(to, end)) {
            d[a - base] = data[a - base]
            f[a - base] = defined[a - base]
        }
        return HexDocument(base, d, f)
    }

    /** Runs of consecutive defined bytes as (startAddress, length). */
    fun runs(): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < data.size) {
            if (!defined[i]) { i++; continue }
            val s = i
            while (i < data.size && defined[i]) i++
            out.add((base + s) to (i - s))
        }
        return out
    }

    /**
     * Blocks (key = start address, aligned to [blockSize] from [start]) that hold at least one defined byte inside
     * [start, start + size). Undefined bytes are padded with 0x00, the erased value of STM8 flash. Same shape as
     * [IntelHexImage.blocks], so it can be passed straight to the flash programmer.
     */
    fun blocks(start: Int, size: Int, blockSize: Int): Map<Int, ByteArray> {
        val out = java.util.TreeMap<Int, ByteArray>()
        for (a in maxOf(start, base) until minOf(start + size, end)) {
            if (!defined[a - base]) continue
            val blockStart = start + ((a - start) / blockSize) * blockSize
            val block = out.getOrPut(blockStart) { ByteArray(blockSize) }
            block[a - blockStart] = data[a - base]
        }
        return out
    }

    /** Intel HEX text: 16-byte data records, extended linear address records above 64 KB, end-of-file record. */
    fun toIntelHex(): String {
        val sb = StringBuilder()
        var upper = 0
        fun record(addr: Int, type: Int, payload: ByteArray) {
            var sum = payload.size + ((addr shr 8) and 0xFF) + (addr and 0xFF) + type
            sb.append(':').append("%02X".format(payload.size)).append("%04X".format(addr and 0xFFFF)).append("%02X".format(type))
            for (b in payload) { sb.append("%02X".format(b.toInt() and 0xFF)); sum += b.toInt() and 0xFF }
            sb.append("%02X".format((-sum) and 0xFF)).append('\n')
        }
        for ((start, length) in runs()) {
            var a = start
            val stop = start + length
            while (a < stop) {
                val hi = (a ushr 16) and 0xFFFF
                if (hi != upper) {
                    record(0, 0x04, byteArrayOf((hi shr 8).toByte(), hi.toByte()))
                    upper = hi
                }
                val toBoundary = 0x10000 - (a and 0xFFFF)
                val n = minOf(16, stop - a, toBoundary)
                record(a and 0xFFFF, 0x00, ByteArray(n) { data[a - base + it] })
                a += n
            }
        }
        record(0, 0x01, ByteArray(0))
        return sb.toString()
    }

    /** Raw binary from the lowest to the highest defined address; gaps are filled with [fill]. Empty if nothing is defined. */
    fun toBin(fill: Int = 0x00): ByteArray {
        val lo = lowestDefined() ?: return ByteArray(0)
        val hi = highestDefined() ?: return ByteArray(0)
        return ByteArray(hi - lo + 1) { i -> if (defined[lo - base + i]) data[lo - base + i] else fill.toByte() }
    }

    companion object {
        const val MAX_WINDOW = 1 shl 20

        fun empty(base: Int, size: Int): HexDocument {
            require(size in 1..MAX_WINDOW) { "bad window size" }
            return HexDocument(base, ByteArray(size), BooleanArray(size))
        }

        /** Fully defined window, e.g. the result of reading the chip. */
        fun fromBytes(base: Int, bytes: ByteArray): HexDocument {
            require(bytes.size in 1..MAX_WINDOW) { "bad window size" }
            return HexDocument(base, bytes.copyOf(), BooleanArray(bytes.size) { true })
        }

        /**
         * Window = [minStart, minStart + minSize) widened (to 16-byte boundaries) so that every byte of [image] fits.
         * Only the bytes that are in the image are defined.
         */
        fun fromImage(image: IntelHexImage, minStart: Int, minSize: Int): HexDocument {
            var lo = minStart
            var hi = minStart + minSize
            if (!image.isEmpty) {
                lo = minOf(lo, image.lowAddress)
                hi = maxOf(hi, image.highAddress + 1)
            }
            lo = lo and 0xF.inv()
            hi = (hi + 15) and 0xF.inv()
            require(hi - lo in 1..MAX_WINDOW) { "The file spans 0x%X..0x%X, which is too large to show.".format(lo, hi - 1) }
            val d = ByteArray(hi - lo)
            val f = BooleanArray(hi - lo)
            for (a in image.addresses()) {
                d[a - lo] = image.get(a)!!.toByte()
                f[a - lo] = true
            }
            return HexDocument(lo, d, f)
        }

        /** A .bin file has no addresses, so the caller says where it starts (flash start for firmware). */
        fun fromBin(base: Int, bytes: ByteArray, minSize: Int = 0): HexDocument {
            require(bytes.isNotEmpty()) { "The file is empty." }
            val size = ((maxOf(bytes.size, minSize) + 15) and 0xF.inv())
            require(size <= MAX_WINDOW) { "The file is too large to show." }
            val d = ByteArray(size)
            val f = BooleanArray(size)
            System.arraycopy(bytes, 0, d, 0, bytes.size)
            for (i in bytes.indices) f[i] = true
            return HexDocument(base, d, f)
        }
    }
}
