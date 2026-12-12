package com.example.ardroid.stm8

import com.example.ardroid.usb.StLinkConnection
import java.io.IOException

/** CPU registers as read from the STM8 debug module while the core is stalled. */
data class Stm8Registers(val a: Int, val pc: Int, val x: Int, val y: Int, val sp: Int, val cc: Int) {
    /** CCR flags (V . I1 H I0 N Z C). */
    fun flagString(): String {
        val names = listOf(7 to 'V', 5 to '1', 4 to 'H', 3 to '0', 2 to 'N', 1 to 'Z', 0 to 'C')
        return names.joinToString("") { (bit, n) -> if ((cc shr bit) and 1 != 0) n.toString() else "-" }
    }
}

enum class StopReason { HALT_REQUEST, BREAKPOINT_1, BREAKPOINT_2, STEP, UNKNOWN }

/**
 * STM8 SWIM debug-module driver: halt, run, step, registers, memory and two hardware breakpoints.
 *
 * Register map and bit meanings follow the debug-module description used by OpenOCD's STM8 target:
 *   CPU registers (readable while stalled)  0x7F00 A, 0x7F01..03 PC (PCE,PCH,PCL), 0x7F04 X, 0x7F06 Y, 0x7F08 SP, 0x7F0A CCR
 *   DM_BK1RE/H/L 0x7F90..92, DM_BK2RE/H/L 0x7F93..95 (24-bit comparator addresses, 0xFFFFFF = unused)
 *   DM_CR1 0x7F96 (comparator mode), DM_CSR1 0x7F98 (STE 0x40, STF 0x20, RST 0x10, BK2F 0x04, BK1F 0x02),
 *   DM_CSR2 0x7F99 (SWBRK 0x20, SWBKF 0x10, STALL 0x08, FLUSH 0x01)
 * Not verified on real hardware yet: breakpoints and stepping are exercised against a simulator only.
 */
class Stm8Debugger(private val swim: StLinkSwim, private val log: (String) -> Unit = {}) {
    companion object {
        const val REGS = 0x7F00
        const val BK1 = 0x7F90
        const val BK2 = 0x7F93
        const val CR1 = 0x7F96
        const val CSR1 = 0x7F98
        const val CSR2 = 0x7F99

        const val STE = 0x40; const val STF = 0x20; const val RST = 0x10; const val BK2F = 0x04; const val BK1F = 0x02
        const val SWBRK = 0x20; const val SWBKF = 0x10; const val STALL = 0x08; const val FLUSH = 0x01
        const val CC_I0 = 0x08; const val CC_I1 = 0x20
        const val CR1_EXEC = 0x5 shl 3          // execute-address match on both comparators
        const val UNUSED = 0xFFFFFF
        const val SLOTS = 2
    }

    private val bp = IntArray(SLOTS) { UNUSED }

    /** Addresses currently armed in the two comparators (null = free). */
    fun breakpoints(): List<Int?> = bp.map { if (it == UNUSED) null else it }

    private fun csr2() = swim.readByte(CSR2)
    private fun setCsr2(v: Int) = swim.writeByte(CSR2, v and 0xFF)

    fun isHalted(): Boolean = (csr2() and STALL) != 0

    /** Stops the core at the next instruction boundary. */
    fun halt() {
        if (!isHalted()) setCsr2(csr2() or STALL)
        waitHalted(200)
    }

    private fun waitHalted(timeoutMs: Long) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (isHalted()) return
            Thread.sleep(2)
        }
        throw IOException("The CPU did not stop (no STALL). Is the chip held in reset or in a sleep mode?")
    }

    fun readRegisters(): Stm8Registers {
        val r = swim.readRange(REGS, 11).map { it.toInt() and 0xFF }
        return Stm8Registers(
            a = r[0],
            pc = (r[1] shl 16) or (r[2] shl 8) or r[3],
            x = (r[4] shl 8) or r[5],
            y = (r[6] shl 8) or r[7],
            sp = (r[8] shl 8) or r[9],
            cc = r[10],
        )
    }

    fun writeRegisters(r: Stm8Registers) {
        swim.writeBlock(REGS, byteArrayOf(
            r.a.toByte(), (r.pc shr 16).toByte(), (r.pc shr 8).toByte(), r.pc.toByte(),
            (r.x shr 8).toByte(), r.x.toByte(), (r.y shr 8).toByte(), r.y.toByte(),
            (r.sp shr 8).toByte(), r.sp.toByte(), r.cc.toByte(),
        ))
    }

    fun setPc(pc: Int) = writeRegisters(readRegisters().copy(pc = pc))

    fun readMemory(address: Int, length: Int): ByteArray = swim.readRange(address, length)
    fun writeMemory(address: Int, data: ByteArray) { if (data.isNotEmpty()) swim.writeBlock(address, data) }

    // ---- breakpoints ----

    private fun programComparators() {
        for (slot in 0 until SLOTS) {
            val base = if (slot == 0) BK1 else BK2
            val a = bp[slot]
            swim.writeBlock(base, byteArrayOf((a shr 16).toByte(), (a shr 8).toByte(), a.toByte()))
        }
        swim.writeByte(CR1, CR1_EXEC)
    }

    /** Arms [slot] (0 or 1) to stop before the instruction at [address] runs. */
    fun setBreakpoint(slot: Int, address: Int) {
        require(slot in 0 until SLOTS) { "Only $SLOTS hardware breakpoints" }
        require(address in 0..0xFFFFFE) { "Bad address" }
        bp[slot] = address
        programComparators()
        log("Breakpoint ${slot + 1} at 0x%04X".format(address))
    }

    fun clearBreakpoint(slot: Int) {
        require(slot in 0 until SLOTS)
        bp[slot] = UNUSED
        programComparators()
        log("Breakpoint ${slot + 1} cleared")
    }

    fun clearAllBreakpoints() { bp.fill(UNUSED); programComparators() }

    // ---- run control ----

    /** Best effort: forget the previous stop's flags so the next stop is reported correctly. */
    private fun clearStopFlags() {
        val c1 = swim.readByte(CSR1)
        val cleared = c1 and (STF or BK1F or BK2F).inv()
        if (cleared != c1) swim.writeByte(CSR1, cleared)
    }

    /** Lets the core run: flush the prefetch queue, drop STALL, arm software break (same order OpenOCD uses). */
    private fun exitDebug() {
        setCsr2(csr2() or FLUSH)
        setCsr2(csr2() and STALL.inv())
        setCsr2(csr2() or SWBRK)
    }

    /** Executes exactly one instruction. Interrupts are masked for the step unless [stepIrq]. Returns the new registers. */
    fun step(stepIrq: Boolean = false): Stm8Registers {
        if (!isHalted()) halt()
        val before = readRegisters()
        clearStopFlags()
        if (!stepIrq) swim.writeByte(REGS + 10, before.cc or CC_I0 or CC_I1)
        swim.writeByte(CSR1, swim.readByte(CSR1) or STE)
        exitDebug()
        waitHalted(500)
        swim.writeByte(CSR1, swim.readByte(CSR1) and STE.inv())
        val after = readRegisters()
        // Restore the interrupt mask bits the program had, keep everything else the step produced.
        val restored = if (stepIrq) after.cc else (after.cc and (CC_I0 or CC_I1).inv()) or (before.cc and (CC_I0 or CC_I1))
        if (restored != after.cc) swim.writeByte(REGS + 10, restored)
        return after.copy(cc = restored)
    }

    /** Runs until a breakpoint or [halt]. If a breakpoint sits at the current PC it is stepped over first. */
    fun resume() {
        if (!isHalted()) return
        val pc = readRegisters().pc
        if (bp.any { it == pc }) {
            val saved = bp.copyOf()
            bp.fill(UNUSED); programComparators()
            step()
            saved.copyInto(bp); programComparators()
        }
        clearStopFlags()
        exitDebug()
    }

    /** Why the core is stopped, or null while it runs. Reading CSR1 flags does not disturb the target. */
    fun pollStop(): StopReason? {
        val c2 = csr2()
        if ((c2 and STALL) == 0) return null
        val c1 = swim.readByte(CSR1)
        return when {
            (c1 and BK1F) != 0 -> StopReason.BREAKPOINT_1
            (c1 and BK2F) != 0 -> StopReason.BREAKPOINT_2
            (c1 and STF) != 0 -> StopReason.STEP
            (c2 and SWBKF) != 0 -> StopReason.BREAKPOINT_1
            else -> StopReason.HALT_REQUEST
        }
    }

    /** Leaves the target running with no breakpoints. */
    fun detach() {
        runCatching { clearAllBreakpoints() }
        runCatching { swim.writeByte(CSR1, swim.readByte(CSR1) and STE.inv()) }
        runCatching { if (isHalted()) exitDebug() }
    }
}

/**
 * A debug link that stays open across many operations (unlike [Stm8Session.run], which closes after each job).
 * [connect] retries the connection the same way uploads do, then halts the core.
 */
class Stm8DebugLink private constructor(
    private val usb: StLinkConnection,
    val swim: StLinkSwim,
    val debugger: Stm8Debugger,
) {
    companion object {
        fun connect(
            openUsb: () -> Result<StLinkConnection>,
            say: (String) -> Unit,
            pauseBetweenAttemptsMs: Long = 500,
            haltOnConnect: Boolean = true,
        ): Result<Stm8DebugLink> {
            var lastError = "Could not connect"
            for (attempt in 1..Stm8Session.ATTEMPTS) {
                if (attempt > 1) {
                    say("Attempt $attempt of ${Stm8Session.ATTEMPTS}: reconnecting from scratch")
                    if (pauseBetweenAttemptsMs > 0) Thread.sleep(pauseBetweenAttemptsMs)
                }
                val fast = attempt < Stm8Session.ATTEMPTS
                val usb = openUsb().getOrElse { return Result.failure(it) }
                val swim = StLinkSwim(usb, say)
                try {
                    swim.open(fast)
                    val dbg = Stm8Debugger(swim, say)
                    if (haltOnConnect) { dbg.halt(); say("CPU halted") }
                    return Result.success(Stm8DebugLink(usb, swim, dbg))
                } catch (e: IOException) {
                    lastError = e.message ?: lastError
                    say("Attempt $attempt failed: $lastError")
                    swim.release(); usb.close()
                } catch (t: Throwable) {
                    swim.release(); usb.close()
                    return Result.failure(t)
                }
            }
            return Result.failure(IOException("$lastError (gave up after ${Stm8Session.ATTEMPTS} attempts)"))
        }
    }

    /** Releases the chip (runs normally, breakpoints removed) and closes the USB link. Never throws. */
    fun disconnect() {
        debugger.detach()
        runCatching { swim.close() }
        runCatching { usb.close() }
    }
}
