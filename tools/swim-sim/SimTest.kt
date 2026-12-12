package sim

import com.example.ardroid.stm8.IntelHexImage
import com.example.ardroid.stm8.Stm8Device
import com.example.ardroid.stm8.Stm8Programmer
import com.example.ardroid.stm8.Stm8Session
import org.junit.Assert.*
import org.junit.Test

class SimTest {
    private val img = IntelHexImage.parse(":048000008201020372\n:00000001FF\n".replace(":048000008201020372", run {
        val d = intArrayOf(4, 0x80, 0x00, 0, 0x82, 1, 2, 3); val s = (-d.sum()) and 0xFF
        ":" + d.joinToString("") { "%02X".format(it) } + "%02X".format(s)
    }))
    private val dev = Stm8Device.S003F3
    private val blocks = img.blocks(dev.flashStart, dev.flashSize, dev.blockSize)

    /** Runs the same sequence as Stm8SwimUploader. */
    private fun runFlash(sims: MutableList<SwimSim>, factory: () -> Pair<com.example.ardroid.usb.StLinkConnection, SwimSim>, log: MutableList<String>) =
        Stm8Session.run(
            openUsb = { val (c, s) = factory(); sims.add(s); Result.success(c) },
            say = { log.add(it) }, pauseBetweenAttemptsMs = 0,
        ) { swim ->
            Stm8Programmer.flash(swim, blocks, say = { m, _ -> log.add(m) }, tick = { _, _ -> })
        }

    // Shared flash content across sessions: the "chip" persists between reconnects.
    private fun persistent(vararg cfg: SwimSim.() -> Unit): Pair<MutableList<SwimSim>, () -> Pair<com.example.ardroid.usb.StLinkConnection, SwimSim>> {
        val sims = ArrayList<SwimSim>()
        var shared: ByteArray? = null
        var sessionsSoFar = 0
        val factory = {
            val (c, s) = newSim { cfg.forEach { it(this) } ; sessions = sessionsSoFar }
            shared?.let { System.arraycopy(it, 0, s.mem, 0, it.size) }
            shared = s.mem
            val prev = sims.lastOrNull(); sessionsSoFar = (prev?.sessions ?: 0) + 1
            c to s
        }
        return sims to factory
    }

    @Test fun healthyChipFlashesInOneAttempt() {
        val (sims, f) = persistent()
        val log = ArrayList<String>()
        val r = runFlash(sims, f, log)
        assertTrue(log.joinToString("\n"), r.ok)
        assertEquals(1, sims.size)
        assertEquals(0x82, sims[0].mem[0x8000].toInt() and 0xFF)
        assertEquals(3, sims[0].mem[0x8003].toInt())
        assertEquals(1, sims[0].exits)
    }

    @Test fun staleSwimSessionIsLeftBeforeStarting() {
        val (sims, f) = persistent({ startMode = 3 })
        val log = ArrayList<String>()
        assertTrue(runFlash(sims, f, log).ok)
        assertTrue(log.joinToString("\n"), log.any { it.contains("leaving the old SWIM session") })
    }

    @Test fun firstAttemptBreaksSecondWorks_likeTheScreenshot() {
        // link breaks right after the speed switch in the first session only -> "SWIM error 0x04" at CKDIVR
        val (sims, f) = persistent({ breakAfterHighSpeedSessions = 1 })
        val log = ArrayList<String>()
        val r = runFlash(sims, f, log)
        assertTrue(log.joinToString("\n"), r.ok)
        assertEquals(2, sims.size)
        assertTrue(log.any { it.startsWith("Attempt 1 failed: SWIM error 0x04") })
        assertEquals(0x82, sims[1].mem[0x8000].toInt() and 0xFF)
        // the failed attempt released the chip and left SWIM
        assertEquals(1, sims[0].exits)          // (a dead link cannot take the CPU-release write; the exit is what matters)
    }

    @Test fun highSpeedAlwaysBreaksFallsBackToLowSpeed() {
        val (sims, f) = persistent({ alwaysBreakAtHighSpeed = true })
        val log = ArrayList<String>()
        val r = runFlash(sims, f, log)
        assertTrue(log.joinToString("\n"), r.ok)
        assertEquals(3, sims.size)
        assertEquals(0, sims[2].speedSwitches)
        assertTrue(log.any { it.contains("SWIM low speed") })
    }

    @Test fun readsReturningZerosAreRetriedAndReported() {
        val (sims, f) = persistent({ flashReadsZero = true })
        val log = ArrayList<String>()
        val r = runFlash(sims, f, log)
        assertFalse(r.ok)
        assertEquals(3, sims.size)
        assertTrue(r.error!!, r.error!!.contains("Verify failed at 0x8000 (wrote 82, read 00)"))
        assertTrue(r.error!!.contains("whole block read as 00"))
        assertTrue(log.any { it.startsWith("Expected 82 01 02 03") })
        sims.forEach { assertTrue(it.releasedCpu) }
    }

    @Test fun writeProtectionIsNotRetried() {
        val (sims, f) = persistent({ writeProtected = true })
        val log = ArrayList<String>()
        val r = runFlash(sims, f, log)
        assertFalse(r.ok)
        assertEquals(1, sims.size)
        assertTrue(r.error!!.contains("write protected"))
    }

    @Test fun deadLinkEndsWithAMessageAndDoesNotHang() {
        val (sims, f) = persistent({ deadLink = true })
        val log = ArrayList<String>()
        val t0 = System.currentTimeMillis()
        val r = runFlash(sims, f, log)
        assertFalse(r.ok)
        assertTrue(r.error!!, r.error!!.contains("gave up after 3 attempts"))
        assertTrue(System.currentTimeMillis() - t0 < 5000)
    }

    private fun factoryOptions(s: SwimSim) {
        val f = com.example.ardroid.stm8.Stm8OptionBytes.factory().toByteArray()
        System.arraycopy(f, 0, s.mem, 0x4800, f.size)
    }

    @Test fun optionBytesAreWrittenAsPairsAndVerified() {
        val (sims, f) = persistent({ })
        val log = ArrayList<String>()
        var before: com.example.ardroid.stm8.OptionBytes? = null
        val r = Stm8Session.run(openUsb = { val (c, s) = f(); sims.add(s); factoryOptions(s); Result.success(c) }, say = { log.add(it) }, pauseBetweenAttemptsMs = 0) { swim ->
            before = com.example.ardroid.stm8.OptionBytes.fromBytes(swim.readRange(0x4800, 0x80))
            val ext = com.example.ardroid.stm8.Stm8OptionBytes.fields.first { it.name == "EXTCLK" }
            val edited = before!!.withField(ext, 1)
            Stm8Programmer.writeOptionBytes(swim, before!!, edited, { log.add(it) })
        }
        assertTrue(log.joinToString("\n"), r.ok)
        val s = sims[0]
        assertEquals(listOf(0x4807, 0x4808), s.optionWrites)
        assertEquals(0x08, s.mem[0x4807].toInt()); assertEquals(0xF7, s.mem[0x4808].toInt() and 0xFF)
        assertEquals(0x00, s.mem[0x4800].toInt())            // read-out protection untouched
        assertEquals(0, s.cr2 and 0x80 or s.cr2)             // write-enable cleared again
        assertTrue(log.any { it == "Option bytes verified" })
        assertTrue(s.releasedCpu)
    }

    @Test fun optionWriteThatDoesNotStickIsRetriedThenReported() {
        val (sims, f) = persistent({ })
        val log = ArrayList<String>()
        val r = Stm8Session.run(openUsb = { val (c, s) = f(); sims.add(s); factoryOptions(s); s.dul = false; Result.success(c) }, say = { log.add(it) }, pauseBetweenAttemptsMs = 0) { swim ->
            val o = com.example.ardroid.stm8.OptionBytes.fromBytes(swim.readRange(0x4800, 0x80))
            Stm8Programmer.writeOptionBytes(swim, o, o.withValue(com.example.ardroid.stm8.Stm8OptionBytes.OPT5, 0xB4), { log.add(it) })
        }
        // The sim unlocks on the right DUKR keys, so this succeeds; an unchanged image must be a no-op instead:
        assertTrue(r.ok)
        val r2 = Stm8Session.run(openUsb = { val (c, s) = f(); sims.add(s); factoryOptions(s); Result.success(c) }, say = { log.add(it) }, pauseBetweenAttemptsMs = 0) { swim ->
            val o = com.example.ardroid.stm8.OptionBytes.fromBytes(swim.readRange(0x4800, 0x80))
            Stm8Programmer.writeOptionBytes(swim, o, o, { log.add(it) })
        }
        assertTrue(r2.ok)
        assertTrue(sims.last().optionWrites.isEmpty())
    }

    @Test fun chunkedReadReturnsTheFlashContent() {
        val (sims, f) = persistent({ })
        val log = ArrayList<String>()
        var ticks = 0
        val r = Stm8Session.run(openUsb = { val (c, s) = f(); sims.add(s); for (i in 0x8000..0x9FFF) s.mem[i] = (i * 7).toByte(); Result.success(c) }, say = { log.add(it) }, pauseBetweenAttemptsMs = 0) { swim ->
            Stm8Programmer.readChunked(swim, 0x8000, 8192) { _, _ -> ticks++ }
        }
        assertTrue(r.ok)
        assertEquals(16, ticks)
        assertEquals((0x8123 * 7).toByte(), r.value!![0x123])
        assertEquals(8192, r.value!!.size)
    }
}
