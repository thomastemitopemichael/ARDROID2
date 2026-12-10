package com.example.ardroid.uploader

import java.security.MessageDigest

/**
 * Structural checks on the binaries that are about to be flashed to an ESP32-family chip.
 * They catch a corrupt or mismatching image on the phone, before it is written and the board
 * ends up in a boot loop ("invalid header", "partition table", "no bootable app partitions").
 */
object EspImageValidator {

    class Partition(val name: String, val type: Int, val subtype: Int, val offset: Long, val size: Long)
    class PartitionTable(val entries: List<Partition>, val error: String?)

    private fun u8(d: ByteArray, i: Int): Int = d[i].toInt() and 0xFF
    private fun u32(d: ByteArray, i: Int): Long =
        (u8(d, i).toLong()) or (u8(d, i + 1).toLong() shl 8) or (u8(d, i + 2).toLong() shl 16) or (u8(d, i + 3).toLong() shl 24)

    fun chipIdForMcu(mcu: String): Int {
        val m = mcu.lowercase()
        return when {
            m.contains("s3") -> 0x0009
            m.contains("s2") -> 0x0002
            m.contains("c3") -> 0x0005
            m.contains("c2") -> 0x000C
            m.contains("c6") -> 0x000D
            m.contains("h2") -> 0x0010
            m.contains("p4") -> 0x0012
            else -> 0x0000
        }
    }

    /** Flash size in bytes encoded in an image header (byte 3, high nibble), or null if unknown. */
    fun flashSizeBytes(image: ByteArray): Long? {
        if (image.size < 4 || u8(image, 0) != 0xE9) return null
        return when (u8(image, 3) ushr 4) {
            0 -> 1L shl 20
            1 -> 2L shl 20
            2 -> 4L shl 20
            3 -> 8L shl 20
            4 -> 16L shl 20
            5 -> 32L shl 20
            6 -> 64L shl 20
            7 -> 128L shl 20
            else -> null
        }
    }

    /** Checks an application or bootloader image. Returns null when it is fine, otherwise the problem. */
    fun checkImage(data: ByteArray, expectedChipId: Int?): String? {
        if (data.size < 32) return "file is too small (${data.size} bytes)"
        if (u8(data, 0) != 0xE9) return "the first byte is 0x%02X, not the 0xE9 image marker".format(u8(data, 0))
        val segments = u8(data, 1)
        if (segments == 0 || segments > 16) return "invalid segment count $segments"
        val chip = u8(data, 12) or (u8(data, 13) shl 8)
        if (expectedChipId != null && chip != expectedChipId) {
            return "it was built for chip id 0x%04X but this board needs 0x%04X".format(chip, expectedChipId)
        }
        val maxRevFull = u8(data, 17) or (u8(data, 18) shl 8)
        if (chip == 0x0000 && maxRevFull in 1..299) {
            return "it only allows ESP32 chip revisions up to v${maxRevFull / 100}.${"%02d".format(maxRevFull % 100)}, " +
                "so newer chips (v3.x) refuse to boot it"
        }
        // esp_app_desc_t sits at the start of the first (DROM) segment, after the 24-byte image header and
        // the 8-byte segment header. A bad ELF-SHA patch used to clobber its efuse-revision fields.
        if (data.size >= 32 + 180 && u32(data, 32) == 0xABCD5432L) {
            val minEfuse = u8(data, 32 + 176) or (u8(data, 32 + 177) shl 8)
            val maxEfuse = u8(data, 32 + 178) or (u8(data, 32 + 179) shl 8)
            if (minEfuse > 999 || (minEfuse > maxEfuse && maxEfuse != 0)) {
                return "its app descriptor is corrupt (efuse block revision v${minEfuse / 100}.${minEfuse % 100} required, " +
                    "the chip would refuse to boot it) - rebuild with a clean build"
            }
        }
        val hashAppended = u8(data, 23) == 1
        var pos = 24
        var checksum = 0xEF
        for (i in 0 until segments) {
            if (pos + 8 > data.size) return "segment ${i + 1} header is cut off"
            val len = u32(data, pos + 4)
            pos += 8
            if (len > 0x1000000L || pos + len > data.size) return "segment ${i + 1} is cut off (needs $len bytes)"
            val n = len.toInt()
            for (j in 0 until n) checksum = checksum xor u8(data, pos + j)
            pos += n
        }
        val checksumIdx = ((pos + 1 + 15) / 16) * 16 - 1
        if (checksumIdx >= data.size) return "the checksum byte is missing"
        if (u8(data, checksumIdx) != (checksum and 0xFF)) {
            return "checksum mismatch (stored 0x%02X, computed 0x%02X)".format(u8(data, checksumIdx), checksum and 0xFF)
        }
        if (hashAppended) {
            val end = checksumIdx + 1
            if (end + 32 > data.size) return "the SHA-256 digest is missing"
            val md = MessageDigest.getInstance("SHA-256").digest(data.copyOfRange(0, end))
            for (i in 0 until 32) {
                if (md[i] != data[end + i]) return "the SHA-256 digest does not match"
            }
        }
        return null
    }

    /** Parses a binary partition table (32-byte 0xAA50 records, optional 0xEBEB MD5 record). */
    fun parsePartitionTable(data: ByteArray): PartitionTable {
        val out = mutableListOf<Partition>()
        var i = 0
        while (i + 32 <= data.size) {
            val b0 = u8(data, i)
            val b1 = u8(data, i + 1)
            if (b0 == 0xEB && b1 == 0xEB) {
                val md = MessageDigest.getInstance("MD5").digest(data.copyOfRange(0, i))
                for (k in 0 until 16) {
                    if (md[k] != data[i + 16 + k]) return PartitionTable(out, "its MD5 record does not match the entries")
                }
                return PartitionTable(out, null)
            }
            if (b0 == 0xFF && b1 == 0xFF) return PartitionTable(out, null)
            if (b0 != 0xAA || b1 != 0x50) return PartitionTable(out, "bad entry marker at byte $i")
            val nameBytes = data.copyOfRange(i + 12, i + 28)
            val nameLen = nameBytes.indexOf(0).let { if (it < 0) nameBytes.size else it }
            out.add(
                Partition(
                    name = String(nameBytes, 0, nameLen, Charsets.US_ASCII),
                    type = u8(data, i + 2),
                    subtype = u8(data, i + 3),
                    offset = u32(data, i + 4),
                    size = u32(data, i + 8),
                )
            )
            i += 32
        }
        return PartitionTable(out, null)
    }
}
