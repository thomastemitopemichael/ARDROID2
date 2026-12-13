package com.example

import com.example.ardroid.compiler.Ch32vBuilder
import com.example.ardroid.core.model.DiagnosticSeverity
import org.junit.Assert.*
import org.junit.Test

class Ch32vBuilderTest {
    @Test fun flagsTargetRv32ecAndTheMcu() {
        val f = Ch32vBuilder.compileFlags("ch32v003f4p6", 48, listOf("/p", "/fun"))
        assertTrue("-march=rv32ec_zicsr" in f && "-mabi=ilp32e" in f && "-nostdlib" in f)
        assertTrue("-DCH32V003=1" in f)
        assertTrue("-DF_CPU=48000000UL" in f)
        assertTrue("-I/fun" in f)
    }

    @Test fun linkFlagsUseTheGeneratedScript() {
        assertEquals(listOf("-T", "/x/ch32v003.ld", "-Wl,--gc-sections", "-fno-use-linker-plugin", "-Wl,-Map=/m.map", "-lgcc"), Ch32vBuilder.linkFlags("/x/ch32v003.ld", "/m.map"))
        assertEquals(listOf("-T", "/x/a.ld", "-Wl,--gc-sections", "-fno-use-linker-plugin", "-lgcc"), Ch32vBuilder.linkFlags("/x/a.ld"))
    }

    @Test fun gccDiagnosticsAreParsed() {
        val out = """
            /p/main.c:12:5: error: 'x' undeclared (first use in this function)
            /p/main.c:3:1: warning: unused variable 'y' [-Wunused-variable]
            some noise
        """.trimIndent()
        val d = Ch32vBuilder.parseDiagnostics(out)
        assertEquals(2, d.size)
        assertEquals("main.c", d[0].file); assertEquals(12, d[0].line); assertEquals(5, d[0].column)
        assertEquals(DiagnosticSeverity.ERROR, d[0].severity); assertEquals(DiagnosticSeverity.WARNING, d[1].severity)
    }
}
