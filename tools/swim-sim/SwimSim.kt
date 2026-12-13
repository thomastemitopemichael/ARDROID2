package sim

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import com.example.ardroid.usb.StLinkConnection

/** A fake ST-Link V2 + STM8S003 speaking the packet layouts StLinkSwim uses. Faults are switchable. */
class SwimSim(
    val inEp: UsbEndpoint, val outEp: UsbEndpoint,
    /** high-speed switch breaks the link until SWIM is left again (first N sessions) */
    var breakAfterHighSpeedSessions: Int = 0,
    var alwaysBreakAtHighSpeed: Boolean = false,
    var deadLink: Boolean = false,
    var writeProtected: Boolean = false,
    var flashReadsZero: Boolean = false,
    var startMode: Int = 1,
) : UsbDeviceConnection() {
    val mem = ByteArray(0x10000)
    var mode = startMode
    var sessions = 0            // number of SWIM_ENTER / EXIT cycles seen
    var exits = 0
    var enters = 0
    var broken = false
    var highSpeed = false
    var pul = false
    var pukrStage = 0
    var dukrStage = 0
    val optionWrites = ArrayList<Int>()
    var dul = false
    var eop = false
    var wpErr = false
    private val inQ = ArrayDeque<Byte>()
    private var awaitData: Triple<Int, Int, ByteArray>? = null   // (address, total size, first bytes already received)
    private var rdAddr = 0; private var rdSize = 0
    var lastStatus = 0
    var releasedCpu = false
    var cr2 = 0
    var cpuRunning = false
    var steps = 0
    fun pc() = ((mem[0x7F01].toInt() and 0xFF) shl 16) or ((mem[0x7F02].toInt() and 0xFF) shl 8) or (mem[0x7F03].toInt() and 0xFF)
    fun setPc(v: Int) { mem[0x7F01] = (v shr 16).toByte(); mem[0x7F02] = (v shr 8).toByte(); mem[0x7F03] = v.toByte() }
    fun bpAddr(slot: Int): Int { val b = if (slot == 0) 0x7F90 else 0x7F93
        return ((mem[b].toInt() and 0xFF) shl 16) or ((mem[b + 1].toInt() and 0xFF) shl 8) or (mem[b + 2].toInt() and 0xFF) }
    /** Test hook: the running program reaches the breakpoint in [slot]. */
    fun hitBreakpoint(slot: Int) {
        check(cpuRunning); cpuRunning = false
        setPc(bpAddr(slot)); mem[0x7F99] = (mem[0x7F99].toInt() or 0x08).toByte()
        mem[0x7F98] = (mem[0x7F98].toInt() or (if (slot == 0) 0x02 else 0x04)).toByte()
    }
    var speedSwitches = 0

    private fun q(vararg b: Int) = b.forEach { inQ.addLast(it.toByte()) }

    private fun store(addr: Int, v: Int) {
        when (addr) {
            0x505F -> { pul = pul && (v and 0x02) != 0; dul = dul && (v and 0x08) != 0; return }
            0x5062 -> { // PUKR
                if (pukrStage == 0 && v == 0x56) pukrStage = 1
                else if (pukrStage == 1 && v == 0xAE) { pul = true; pukrStage = 0 } else pukrStage = 0
                return
            }
            0x5064 -> { // DUKR
                if (dukrStage == 0 && v == 0xAE) dukrStage = 1
                else if (dukrStage == 1 && v == 0x56) { dul = true; dukrStage = 0 } else dukrStage = 0
                return
            }
            0x505B -> { cr2 = v; return }
            in 0x4800..0x487F -> {
                if (dul && cr2 == 0x80) { mem[addr] = v.toByte(); eop = true; optionWrites.add(addr) }
                return
            }
            0x7F99 -> {
                if ((v and 0x08) == 0) {
                    releasedCpu = true
                    if ((mem[0x7F98].toInt() and 0x40) != 0) {            // single-step: run one instruction, stall again
                        setPc(pc() + 1); mem[0x7F98] = (mem[0x7F98].toInt() or 0x20).toByte()
                        mem[addr] = (v or 0x08).toByte(); steps++
                        return
                    }
                    cpuRunning = true
                }
                mem[addr] = v.toByte(); return
            }
        }
        mem[addr] = v.toByte()
    }

    private fun progBlock(addr: Int, data: ByteArray) {
        if (addr in 0x8000..0x9FFF) {
            if (!pul || (cr2 and 1) == 0) return
            if (writeProtected) { wpErr = true; return }
            System.arraycopy(data, 0, mem, addr, data.size); eop = true
        } else for (i in data.indices) store(addr + i, data[i].toInt() and 0xFF)
    }

    override fun bulkTransfer(endpoint: UsbEndpoint, buffer: ByteArray, length: Int, timeout: Int): Int {
        if (deadLink) return -1
        if (endpoint === outEp) {
            val pend = awaitData
            if (pend != null) {
                awaitData = null
                val (addr, size, head) = pend
                if (!broken) progBlock(addr, head + buffer.copyOf(size - head.size)); return length
            }
            val c = buffer.map { it.toInt() and 0xFF }
            when (c[0]) {
                0xF1 -> q(0x27, 0x07, 0x83, 0x04, 0x48, 0x37)
                0xF5 -> q(mode, 0)
                0xF3 -> mode = 0
                0xF2 -> mode = 1
                0xF4 -> when (c[1]) {
                    0x00 -> { mode = 3; enters++ }
                    0x01 -> { mode = 1; exits++; broken = false; highSpeed = false; sessions++ }
                    0x02 -> q(1, 2, 3, 4, 5, 6, 7, 8)
                    0x03 -> { if (c[2] == 1) { highSpeed = true; speedSwitches++
                        if (alwaysBreakAtHighSpeed || sessions < breakAfterHighSpeedSessions) broken = true } }
                    0x04, 0x05, 0x06, 0x07, 0x08 -> {}
                    0x09 -> q(lastStatus, 0, 0, 0)      // an error status stays until the next memory command (like stm8flash expects)
                    0x0A -> {
                        // Real layout: the command packet's last 8 bytes already hold the first data bytes; only the rest
                        // (size - 8 bytes) follows as a second transfer.
                        val size = (c[2] shl 8) or c[3]
                        val addr = (c[5] shl 16) or (c[6] shl 8) or c[7]
                        val head = ByteArray(minOf(8, size)) { c[8 + it].toByte() }
                        lastStatus = if (broken) 0x04 else 0
                        if (size > 8) awaitData = Triple(addr, size, head)
                        else if (!broken) progBlock(addr, head)
                    }
                    0x0B -> {
                        rdSize = (c[2] shl 8) or c[3]; rdAddr = (c[5] shl 16) or (c[6] shl 8) or c[7]
                        lastStatus = if (broken) 0x04 else 0
                    }
                    0x0C -> for (i in 0 until rdSize) {
                        val a = rdAddr + i
                        val v = when {
                            broken -> 0
                            flashReadsZero && a in 0x8000..0x9FFF -> 0
                            a == 0x505F -> (if (pul) 2 else 0) or (if (dul) 8 else 0) or (if (eop) 4 else 0) or (if (wpErr) 1 else 0)
                            a == 0x7F80 -> 0x02
                            else -> mem[a].toInt() and 0xFF
                        }
                        if (a == 0x505F) eop = false
                        q(v)
                    }
                    0x0D -> q(64, 0)
                }
            }
            return length
        }
        // IN endpoint
        if (inQ.isEmpty()) return -1
        var n = 0
        while (n < length && inQ.isNotEmpty()) buffer[n++] = inQ.removeFirst()
        return n
    }
}

fun newSim(configure: SwimSim.() -> Unit = {}): Pair<StLinkConnection, SwimSim> {
    val inEp = UsbEndpoint(); val outEp = UsbEndpoint()
    val sim = SwimSim(inEp, outEp); sim.configure(); sim.mode = sim.startMode
    return StLinkConnection(UsbDevice(), sim, UsbInterface(), inEp, outEp) to sim
}
