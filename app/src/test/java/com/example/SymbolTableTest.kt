package com.example
import com.example.ardroid.stm8.*
import org.junit.Assert.*
import org.junit.Test
class SymbolTableTest {
  private val t = SymbolTable(listOf(
    MapSymbol("CODE",0x8100,"_main","m",0x40), MapSymbol("CODE",0x8140,"_delay","m",0x20),
    MapSymbol("CODE",0x8140,"00101\$","m",0), MapSymbol("CODE",0x9000,"_far","m",4)))
  @Test fun names() {
    assertEquals("main", t.describe(0x8100)); assertEquals("main+0x10", t.describe(0x8110))
    assertEquals("delay+0x4", t.describe(0x8144)); assertNull(t.describe(0x8000))
    assertNull("too far from the nearest symbol", t.describe(0x9800))
  }
  @Test fun lookup() { assertEquals(0x8140, t.addressOf("delay")); assertEquals(0x8100, t.addressOf("_main")); assertNull(t.addressOf("nope")) }
}
