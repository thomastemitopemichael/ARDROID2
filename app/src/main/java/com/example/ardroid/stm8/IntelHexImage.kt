package com.example.ardroid.stm8

/** Sparse memory image read from an Intel HEX (.hex / SDCC .ihx) file. */
class IntelHexImage(private val bytes: java.util.TreeMap<Int, Byte>) {
    val totalBytes: Int get() = bytes.size
    val isEmpty: Boolean get() = bytes.isEmpty()
    val lowAddress: Int get() = bytes.firstKey()
    val highAddress: Int get() = bytes.lastKey()

    fun has(address: Int): Boolean = bytes.containsKey(address)
    fun get(address: Int): Int? = bytes[address]?.toInt()?.and(0xFF)
    fun addresses(): Set<Int> = bytes.keys

    /**
     * Block-aligned copy of [start, start+size): every block that contains at least one byte of the image,
     * padded with 0x00 (the erased value of STM8 flash). Key = block start address.
     */
    fun blocks(start: Int, size: Int, blockSize: Int): Map<Int, ByteArray> {
        val out = java.util.TreeMap<Int, ByteArray>()
        for (addr in bytes.keys) {
            if (addr < start || addr >= start + size) continue
            val blockStart = start + ((addr - start) / blockSize) * blockSize
            val block = out.getOrPut(blockStart) { ByteArray(blockSize) }
            block[addr - blockStart] = bytes.getValue(addr)
        }
        return out
    }

    companion object {
        /** Throws IllegalArgumentException with the offending line number on malformed input. */
        fun parse(text: String): IntelHexImage {
            val map = java.util.TreeMap<Int, Byte>()
            var upper = 0
            var ended = false
            var lineNo = 0
            for (raw in text.lineSequence()) {
                lineNo++
                val line = raw.trim()
                if (line.isEmpty()) continue
                require(line[0] == ':') { "line $lineNo: missing ':'" }
                require(line.length >= 11 && line.length % 2 == 1) { "line $lineNo: bad length" }
                val data = ByteArray((line.length - 1) / 2)
                for (i in data.indices) {
                    val v = line.substring(1 + i * 2, 3 + i * 2).toIntOrNull(16)
                    require(v != null) { "line $lineNo: bad hex digits" }
                    data[i] = v.toByte()
                }
                val count = data[0].toInt() and 0xFF
                require(data.size == count + 5) { "line $lineNo: length field does not match" }
                var sum = 0
                for (b in data) sum += b.toInt() and 0xFF
                require(sum and 0xFF == 0) { "line $lineNo: checksum error" }
                val addr = ((data[1].toInt() and 0xFF) shl 8) or (data[2].toInt() and 0xFF)
                when (data[3].toInt() and 0xFF) {
                    0x00 -> for (i in 0 until count) map[upper + addr + i] = data[4 + i]
                    0x01 -> ended = true
                    0x02 -> upper = (((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)) shl 4
                    0x04 -> upper = (((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)) shl 16
                    else -> Unit // start-address records (03/05) do not matter for flashing
                }
                if (ended) break
            }
            return IntelHexImage(map)
        }
    }
}
