package com.example

import com.example.ardroid.stm8.DiffRange
import com.example.ardroid.stm8.HexDiff
import com.example.ardroid.stm8.HexDocument
import com.example.ardroid.stm8.HexText
import com.example.ardroid.stm8.IntelHexImage
import com.example.ardroid.stm8.MapParser
import com.example.ardroid.stm8.MemRegion
import com.example.ardroid.stm8.OptionBytes
import com.example.ardroid.stm8.SizeReport
import com.example.ardroid.stm8.Stm8Device
import com.example.ardroid.stm8.Stm8OptionBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage2PureTest {
    private val sample = ":048000000102030472\n:00000001FF\n"
    private fun doc(): HexDocument = HexDocument.fromImage(IntelHexImage.parse(sample), 0x8000, 8192)

    // ---- HexDocument ----

    @Test fun windowCoversFlashAndOnlyImageBytesAreDefined() {
        val d = doc()
        assertEquals(0x8000, d.base)
        assertEquals(8192, d.size)
        assertEquals(4, d.definedCount)
        assertEquals(3, d.get(0x8002))
        assertNull(d.get(0x8004))
        assertNull(d.get(0x7FFF))
    }

    @Test fun editsAreImmutableAndDefineTheByte() {
        val d = doc()
        val e = d.withByte(0x8004, 0xAB)
        assertNull(d.get(0x8004))
        assertEquals(0xAB, e.get(0x8004))
        assertEquals(5, e.definedCount)
        val p = d.withBytes(0x8000, byteArrayOf(9, 8))
        assertEquals(9, p.get(0x8000)); assertEquals(8, p.get(0x8001)); assertEquals(3, p.get(0x8002))
    }

    @Test(expected = IllegalArgumentException::class) fun editOutsideWindowIsRejected() {
        doc().withByte(0x6000, 1)
    }

    @Test fun intelHexRoundTrip() {
        val e = doc().withBytes(0x8100, ByteArray(40) { it.toByte() })
        val text = e.toIntelHex()
        assertTrue(text.trimEnd().endsWith(":00000001FF"))
        val back = IntelHexImage.parse(text)          // re-parsed by the existing parser, incl. checksums
        assertEquals(44, back.totalBytes)
        assertEquals(39, back.get(0x8100 + 39))
        assertEquals(4, back.get(0x8003))
    }

    @Test fun intelHexSplitsAt16BytesAndAcross64K() {
        val d = HexDocument.empty(0xFFF0, 0x40).withBytes(0xFFF8, ByteArray(24) { (it + 1).toByte() })
        val lines = d.toIntelHex().trim().lines()
        assertTrue(lines.any { it.startsWith(":02000004") })      // extended linear address record
        val img = IntelHexImage.parse(d.toIntelHex())
        assertEquals(24, img.totalBytes)
        assertEquals(1, img.get(0xFFF8))
        assertEquals(24, img.get(0xFFF8 + 23))
        assertEquals(0x10000 + 7, 0xFFF8 + 15)
    }

    @Test fun binExportFillsGaps() {
        val d = HexDocument.empty(0x8000, 64).withByte(0x8000, 1).withByte(0x8003, 4)
        assertArrayEquals(byteArrayOf(1, 0, 0, 4), d.toBin())
        assertArrayEquals(byteArrayOf(1, -1, -1, 4), d.toBin(0xFF))
        assertEquals(0, HexDocument.empty(0, 16).toBin().size)
    }

    @Test fun binImportLandsAtBase() {
        val d = HexDocument.fromBin(0x8000, byteArrayOf(1, 2, 3), minSize = 8192)
        assertEquals(8192, d.size)
        assertEquals(3, d.get(0x8002)); assertNull(d.get(0x8003))
    }

    @Test fun blocksMatchTheFlashProgrammerFormat() {
        val d = doc().withByte(0x8040, 0x55)           // second 64-byte block
        val b = d.blocks(0x8000, 8192, 64)
        assertEquals(setOf(0x8000, 0x8040), b.keys)
        assertEquals(64, b.getValue(0x8000).size)
        assertEquals(0x55, b.getValue(0x8040)[0].toInt())
        // identical to what the existing uploader computes from the same image
        val viaImage = IntelHexImage.parse(sample).blocks(0x8000, 8192, 64)
        assertArrayEquals(viaImage.getValue(0x8000), b.getValue(0x8000))
    }

    @Test fun fullReadBackBecomesEveryBlock() {
        val d = HexDocument.fromBytes(0x8000, ByteArray(8192))
        assertEquals(128, d.blocks(0x8000, 8192, 64).size)
    }

    // ---- HexDiff ----

    @Test fun diffTreatsUndefinedAsErased() {
        val file = doc()                                           // 01 02 03 04, rest undefined
        val chip = HexDocument.fromBytes(0x8000, ByteArray(8192).also { it[0] = 1; it[1] = 2; it[2] = 3; it[3] = 4 })
        assertTrue(HexDiff.compare(file, chip).identical)
        val chip2 = chip.withByte(0x8003, 9).withByte(0x9000, 7)
        val r = HexDiff.compare(file, chip2)
        assertEquals(2, r.differingBytes)
        assertEquals(listOf(DiffRange(0x8003, 1), DiffRange(0x9000, 1)), r.ranges)
        assertEquals(setOf(0x8003, 0x9000), HexDiff.differingAddresses(file, chip2))
    }

    @Test fun diffMergesConsecutiveBytesAndCanBeStrict() {
        val a = HexDocument.fromBytes(0x8000, ByteArray(16))
        val b = a.withBytes(0x8002, byteArrayOf(1, 1, 1))
        assertEquals(listOf(DiffRange(0x8002, 3)), HexDiff.compare(a, b).ranges)
        val c = HexDocument.empty(0x8000, 16).withByte(0x8000, 0)   // defined 00 vs undefined
        assertTrue(HexDiff.compare(c, HexDocument.empty(0x8000, 16)).identical)
        assertFalse(HexDiff.compare(c, HexDocument.empty(0x8000, 16), erased = null).identical)
    }

    @Test fun diffWorksAcrossDifferentWindows() {
        val a = HexDocument.fromBytes(0x4000, ByteArray(16))
        val b = HexDocument.fromBytes(0x4008, ByteArray(16)).withByte(0x4017, 5)
        val r = HexDiff.compare(a, b)
        assertEquals(1, r.differingBytes)
        assertEquals(0x4017, r.ranges.single().start)
    }

    // ---- HexText ----

    @Test fun parsesByteInput() {
        assertArrayEquals(byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte()), HexText.parseHexBytes("AA bb 0xCC"))
        assertArrayEquals(byteArrayOf(1, 2, 0x3F), HexText.parseHexBytes("01,02,3f"))
        assertArrayEquals(byteArrayOf(0x12, 0x34), HexText.parseHexBytes("1234"))
        assertArrayEquals(byteArrayOf(0xF), HexText.parseHexBytes("F"))
        assertNull(HexText.parseHexBytes("")); assertNull(HexText.parseHexBytes("ZZ")); assertNull(HexText.parseHexBytes("123"))
        assertNull(HexText.parseHexBytes("100"))
    }

    @Test fun parsesAddresses() {
        assertEquals(0x8000, HexText.parseAddress("8000"))
        assertEquals(0x8000, HexText.parseAddress("0x8000"))
        assertEquals(0x4800, HexText.parseAddress(" \$4800 "))
        assertNull(HexText.parseAddress("")); assertNull(HexText.parseAddress("xyz")); assertNull(HexText.parseAddress("1234567"))
    }

    @Test fun rowsAndAscii() {
        val d = HexDocument.empty(0x8000, 32).withBytes(0x8000, "Hi!\u0001".toByteArray())
        val r = HexText.row(d, 0x8000, 8)
        assertEquals(listOf(0x48, 0x69, 0x21, 0x01, null, null, null, null), r.bytes)
        assertEquals("Hi!.    ", r.ascii)
        assertEquals(0x8010, HexText.rowStart(0x801B, 16))
    }

    @Test fun findWrapsAround() {
        val d = HexDocument.empty(0x8000, 64).withBytes(0x8004, byteArrayOf(0xDE.toByte(), 0xAD.toByte())).withBytes(0x8030, byteArrayOf(0xDE.toByte(), 0xAD.toByte()))
        val p = byteArrayOf(0xDE.toByte(), 0xAD.toByte())
        assertEquals(0x8004, HexText.find(d, p, 0x8000))
        assertEquals(0x8030, HexText.find(d, p, 0x8005))
        assertEquals(0x8004, HexText.find(d, p, 0x8031))        // wrapped
        assertNull(HexText.find(d, byteArrayOf(1, 2, 3), 0x8000))
    }

    // ---- option bytes ----

    @Test fun factoryOptionBytesAreConsistent() {
        val f = Stm8OptionBytes.factory()
        for (d in Stm8OptionBytes.defs) {
            if (d.complement == null) assertNull(f.isConsistent(d)) else assertEquals(true, f.isConsistent(d))
        }
        assertEquals(0xFF, f.byteAt(0x4802))
        assertFalse(f.isReadProtected)
    }

    @Test fun fieldEditKeepsComplementAndOtherBits() {
        val f = Stm8OptionBytes.factory()
        val ext = Stm8OptionBytes.fields.first { it.name == "EXTCLK" }
        val e = f.withField(ext, 1)
        assertEquals(0x08, e.value(Stm8OptionBytes.OPT4))
        assertEquals(0xF7, e.complementValue(Stm8OptionBytes.OPT4))
        assertEquals(listOf(0x4807, 0x4808), f.changedAddresses(e))
        val prsc = Stm8OptionBytes.fields.first { it.name == "PRSC" }
        assertEquals(0x0B, e.withField(prsc, 3).value(Stm8OptionBytes.OPT4))
        assertEquals(3, e.withField(prsc, 3).fieldValue(prsc))
        assertEquals(1, e.fieldValue(ext))
    }

    @Test fun brokenComplementIsDetectedAndFixedByWriting() {
        val raw = Stm8OptionBytes.factory().toByteArray()
        raw[0x4806 - 0x4800] = 0x00
        val o = OptionBytes.fromBytes(raw)
        assertEquals(false, o.isConsistent(Stm8OptionBytes.OPT3))
        assertEquals(true, o.withValue(Stm8OptionBytes.OPT3, o.value(Stm8OptionBytes.OPT3)).isConsistent(Stm8OptionBytes.OPT3))
    }

    @Test fun ropWarnings() {
        val f = Stm8OptionBytes.factory()
        val rop = Stm8OptionBytes.fields.first { it.name == "ROP" }
        val on = f.withField(rop, Stm8OptionBytes.ROP_ON)
        assertTrue(on.isReadProtected)
        assertEquals(listOf(0x4800), f.changedAddresses(on))     // OPT0 has no complement byte
        assertTrue(on.warningsComparedTo(f).single().contains("locks the chip"))
        assertTrue(f.warningsComparedTo(on).single().contains("erases ALL"))
        assertTrue(f.warningsComparedTo(f).isEmpty())
    }

    // ---- map + size report ----

    private val map = """
Hexadecimal

Area                       Addr        Size        Decimal Bytes (Attributes)
--------------------       ----        ----        ------- ----- ------------
.  .ABS.                   00000000    00000000 =           0. bytes (ABS,CON)

      Value  Global                              Global Defined In Module
      -----  --------------------------------   ------------------------

Area                       Addr        Size        Decimal Bytes (Attributes)
--------------------       ----        ----        ------- ----- ------------
DATA                       00000000    00000005 =           5. bytes (REL,CON)

      Value  Global                              Global Defined In Module
      -----  --------------------------------   ------------------------
     00000000  _counter                           main
     00000004  _flag                              main

Area                       Addr        Size        Decimal Bytes (Attributes)
--------------------       ----        ----        ------- ----- ------------
SSEG                       00000010    00000100 =         256. bytes (REL,CON)

Area                       Addr        Size        Decimal Bytes (Attributes)
--------------------       ----        ----        ------- ----- ------------
CODE                       00008080    000000C5 =         197. bytes (REL,CON)

      Value  Global                              Global Defined In Module
      -----  --------------------------------   ------------------------
     00008080  _main                              main
     00008090  _delay                             main
     000080F0  _helper                            util
     00008080  s_CODE                             main
""".trimIndent()

    @Test fun parsesMapAreasAndSymbols() {
        val m = MapParser.parse(map)
        assertEquals(listOf(".ABS.", "DATA", "SSEG", "CODE"), m.areas.map { it.name })
        assertEquals(0xC5, m.areas.last().size)
        assertEquals(0x8080, m.areas.last().address)
        val code = m.symbols.filter { it.area == "CODE" }
        assertEquals(listOf("_main", "_delay", "_helper"), code.map { it.name })
        assertEquals(0x10, code[0].estimatedSize)                      // up to _delay
        assertEquals(0x8080 + 0xC5 - 0x80F0, code[2].estimatedSize)    // last: up to end of area
        assertEquals("util", code[2].module)
    }

    @Test fun sizeSummaryCombinesHexAndMap() {
        val dev = Stm8Device.S003F3
        val img = IntelHexImage.parse(":0480800001020304" + "%02X".format(0x100 - (4 + 0x80 + 0x80 + 1 + 2 + 3 + 4 and 0xFF) and 0xFF) + "\n:00000001FF\n")
        val s = SizeReport.build(dev, img, MapParser.parse(map))
        assertEquals(4, s.flashUsed)
        assertEquals(8192, s.flashTotal)
        assertEquals(5, s.ramStatic)
        assertEquals(256, s.stackReserve)
        assertEquals(1024, s.ramTotal)
        assertEquals(25, s.ramPercent)                                  // (5 + 256) of 1024
        assertEquals(listOf("_delay", "_helper", "_main"), s.biggestSymbols.map { it.name })   // 96, 85, 16 bytes
        assertEquals(MemRegion.FLASH, SizeReport.regionOf(dev, 0x8000))
        assertEquals(MemRegion.EEPROM, SizeReport.regionOf(dev, 0x4010))
        assertEquals(MemRegion.RAM, SizeReport.regionOf(dev, 0x03FF))
        assertEquals(MemRegion.OTHER, SizeReport.regionOf(dev, 0x0400))
    }

    @Test fun sizeSummaryWithoutMapUsesHexOnly() {
        val s = SizeReport.build(Stm8Device.S003F3, IntelHexImage.parse(sample), null)
        assertEquals(4, s.flashUsed)
        assertNull(s.ramStatic)
        assertTrue(s.areas.isEmpty())
    }
}
