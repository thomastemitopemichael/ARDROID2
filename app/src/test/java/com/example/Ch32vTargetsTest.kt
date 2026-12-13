package com.example

import com.example.ardroid.compiler.Ch32vBuilder
import com.example.ardroid.compiler.Ch32vReport
import com.example.ardroid.compiler.Ch32vTargets
import org.junit.Assert.*
import org.junit.Test

class Ch32vTargetsTest {
    @Test fun v002AndV003AreBothKnown() {
        assertEquals("CH32V002", Ch32vTargets.forMcu("ch32v002a4m6")!!.family)
        assertEquals("CH32V003", Ch32vTargets.forMcu("CH32V003F4P6")!!.family)
        assertEquals("ch32v002.ld", Ch32vTargets.forMcu("ch32v002j4m6")!!.ldName)
        val f = Ch32vBuilder.compileFlags("ch32v002a4m6", 48, emptyList())
        assertTrue("-DCH32V002=1" in f && "-march=rv32ec_zicsr" in f && "-DCH32V003=1" !in f)
    }

    @Test fun biggerChipsGetTheirOwnArchitecture() {
        val v20 = Ch32vBuilder.compileFlags("ch32v203c8t6", 144, emptyList())
        assertTrue("-march=rv32imac_zicsr" in v20 && "-mabi=ilp32" in v20 && "-DCH32V20x=1" in v20 && "-DCH32V203=1" in v20)
        val v30 = Ch32vBuilder.compileFlags("ch32v307vct6", 144, emptyList())
        assertTrue("-march=rv32imafc_zicsr" in v30 && "-mabi=ilp32f" in v30 && "-DCH32V30x=1" in v30)
    }

    @Test fun unknownMcuFallsBackAndNamesAreUnique() {
        assertNull(Ch32vTargets.forMcu("stm32f103"))
        assertEquals("CH32V003", Ch32vTargets.targetMcuName("whatever"))
        assertEquals(Ch32vTargets.all.size, Ch32vTargets.linkerScriptNames().toSet().size)
    }

    @Test fun sizeOutputIsParsed() {
        val out = """
           text	   data	    bss	    dec	    hex	filename
           2512	     16	   1100	   3628	    e2c	/b/blink.elf
        """.trimIndent()
        val s = Ch32vReport.parseSize(out)!!
        assertEquals(2528L, s.flash); assertEquals(1116L, s.ram)
        assertNull(Ch32vReport.parseSize("garbage"))
        val lines = Ch32vReport.summary(s, 16384, 2048)
        assertTrue(lines[0].contains("2528 of 16384"))
        assertTrue(lines.none { it.startsWith("[WARN]") })
        assertTrue(Ch32vReport.summary(Ch32vSizeOver, 1000, 100).any { it.contains("too big") })
    }

    private val Ch32vSizeOver = com.example.ardroid.compiler.Ch32vSize(2000, 0, 200)

    @Test fun nmSymbolsAreRankedBySize() {
        val nm = """
            00000000 00000040 T main
            20000000 00000400 B buffer
            00000100 00000010 t helper
            00000200 00000000 T zero
            00000300 00000008 A abs_symbol
        """.trimIndent()
        val top = Ch32vReport.parseSymbols(nm, 2)
        assertEquals(listOf("buffer", "main"), top.map { it.name })
        assertEquals(0x400L, top[0].size)
    }
}
