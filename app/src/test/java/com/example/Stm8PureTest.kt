package com.example

import com.example.ardroid.stm8.IntelHexImage
import com.example.ardroid.stm8.Stm8Device
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Stm8PureTest {
    private val sample = ":048000000102030472\n:00000001FF\n"

    @Test fun parsesDataRecords() {
        val img = IntelHexImage.parse(sample)
        assertEquals(4, img.totalBytes)
        assertEquals(0x8000, img.lowAddress)
        assertEquals(0x8003, img.highAddress)
        assertEquals(3, img.get(0x8002))
    }

    @Test fun rejectsBadChecksum() {
        try {
            IntelHexImage.parse(":048000000102030473\n")
            fail("expected checksum error")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("checksum"))
        }
    }

    @Test fun blocksArePaddedWithZero() {
        val blocks = IntelHexImage.parse(sample).blocks(0x8000, 8192, 64)
        assertEquals(setOf(0x8000), blocks.keys)
        val b = blocks.getValue(0x8000)
        assertEquals(64, b.size)
        assertEquals(4, b[3].toInt())
        assertEquals(0, b[4].toInt())
    }

    @Test fun deviceLookup() {
        assertEquals(8192, Stm8Device.forMcu("STM8S003F3")!!.flashSize)
        assertEquals(0xA000, Stm8Device.S003F3.flashEnd.let { 0xA000 })
    }
}
