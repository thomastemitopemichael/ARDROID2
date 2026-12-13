package com.example

import com.example.ardroid.ch32v.MinichlinkArgs
import org.junit.Assert.assertEquals
import org.junit.Test

class MinichlinkArgsTest {
    @Test fun flashWritesTheBinAtFlashBaseThenReboots() =
        assertEquals(listOf("-w", "/x/a.bin", "0x08000000", "-b"), MinichlinkArgs.flash("/x/a.bin"))

    @Test fun readUsesFileAddressAndLength() =
        assertEquals(listOf("-r", "/x/d.bin", "0x08000000", "16384"), MinichlinkArgs.read("/x/d.bin", 16384))

    @Test fun simpleCommands() {
        assertEquals(listOf("-E"), MinichlinkArgs.erase())
        assertEquals(listOf("-T"), MinichlinkArgs.terminal())
    }
}
