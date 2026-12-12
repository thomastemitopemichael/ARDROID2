package sim

import com.example.ardroid.stm8.StopReason
import com.example.ardroid.stm8.Stm8DebugLink
import com.example.ardroid.stm8.Stm8Registers
import org.junit.Assert.*
import org.junit.Test

class DebugSimTest {
    private fun connect(cfg: SwimSim.() -> Unit = {}): Pair<Stm8DebugLink, SwimSim> {
        var sim: SwimSim? = null
        val log = ArrayList<String>()
        val r = Stm8DebugLink.connect(
            openUsb = { val (c, s) = newSim(cfg); sim = s; Result.success(c) },
            say = { log.add(it) }, pauseBetweenAttemptsMs = 0,
        )
        assertTrue(r.exceptionOrNull()?.message ?: "", r.isSuccess)
        return r.getOrThrow() to sim!!
    }

    @Test fun connectHaltsTheCpu() {
        val (link, sim) = connect()
        assertTrue(link.debugger.isHalted())
        assertEquals(0x08, sim.mem[0x7F99].toInt() and 0x08)
        link.disconnect()
    }

    @Test fun registersRoundTrip() {
        val (link, sim) = connect()
        val r = Stm8Registers(a = 0x12, pc = 0x008123, x = 0x3456, y = 0x789A, sp = 0x03F0, cc = 0x28)
        link.debugger.writeRegisters(r)
        assertEquals(r, link.debugger.readRegisters())
        assertEquals(0x8123, sim.pc())
        assertEquals("--0N---".length, r.flagString().length)
        link.disconnect()
    }

    @Test fun singleStepAdvancesAndRestoresInterruptMask() {
        val (link, sim) = connect()
        link.debugger.writeRegisters(Stm8Registers(0, 0x8000, 0, 0, 0x3FF, 0x00))
        val after = link.debugger.step()
        assertEquals(0x8001, after.pc)
        assertEquals(1, sim.steps)
        assertEquals("interrupt mask must be what the program had", 0x00, after.cc and 0x28)
        assertTrue(link.debugger.isHalted())
        // STE is turned off again so a later resume really runs
        assertEquals(0, sim.mem[0x7F98].toInt() and 0x40)
        link.disconnect()
    }

    @Test fun twoHardwareBreakpointsAndStop() {
        val (link, sim) = connect()
        val d = link.debugger
        d.setBreakpoint(0, 0x8040)
        d.setBreakpoint(1, 0x80A0)
        assertEquals(listOf<Int?>(0x8040, 0x80A0), d.breakpoints())
        assertEquals(0x8040, sim.bpAddr(0)); assertEquals(0x80A0, sim.bpAddr(1))
        d.setPc(0x8000)
        d.resume()
        assertTrue(sim.cpuRunning)
        assertNull(d.pollStop())
        sim.hitBreakpoint(1)
        assertEquals(StopReason.BREAKPOINT_2, d.pollStop())
        assertEquals(0x80A0, d.readRegisters().pc)
        d.clearBreakpoint(1)
        assertEquals(0xFFFFFF, sim.bpAddr(1))
        link.disconnect()
    }

    @Test fun resumeFromABreakpointStepsOffItFirst() {
        val (link, sim) = connect()
        val d = link.debugger
        d.setBreakpoint(0, 0x8040)
        d.setPc(0x8040)
        d.resume()
        assertEquals("one instruction executed before running", 1, sim.steps)
        assertTrue(sim.cpuRunning)
        assertEquals("breakpoint re-armed after stepping off", 0x8040, sim.bpAddr(0))
        link.disconnect()
    }

    @Test fun disconnectRunsTheChipAndClearsBreakpoints() {
        val (link, sim) = connect()
        link.debugger.setBreakpoint(0, 0x8040)
        link.disconnect()
        assertEquals(0, sim.mem[0x7F99].toInt() and 0x08)
        assertEquals(0xFFFFFF, sim.bpAddr(0))
        assertTrue(sim.exits >= 1)
    }

    @Test fun memoryReadAndWrite() {
        val (link, sim) = connect()
        link.debugger.writeMemory(0x0100, byteArrayOf(1, 2, 3, 4))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), link.debugger.readMemory(0x0100, 4))
        assertEquals(3, sim.mem[0x0102].toInt())
        link.disconnect()
    }

    @Test fun connectRetriesAfterAFailedFirstSession() {
        var n = 0
        val r = Stm8DebugLink.connect(
            openUsb = { n++; Result.success(newSim { alwaysBreakAtHighSpeed = (n == 1) }.first) },
            say = {}, pauseBetweenAttemptsMs = 0,
        )
        assertTrue(r.exceptionOrNull()?.message ?: "", r.isSuccess)
        assertTrue(n >= 1)
        r.getOrThrow().disconnect()
    }
}
