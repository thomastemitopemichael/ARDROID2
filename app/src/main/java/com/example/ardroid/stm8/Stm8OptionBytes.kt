package com.example.ardroid.stm8

/**
 * Option bytes of the STM8S003 / STM8S103 family (0x4800..0x487F). Layout and bit meanings follow the STM8S003F3
 * datasheet; other STM8S parts share the layout of OPT0..OPT5 but may differ in the rest, so check their datasheet.
 *
 * Every option byte except OPT0 (read-out protection) is stored twice: the value and its bitwise complement in the
 * next address. A pair whose complement does not match is treated as invalid by the chip, so values are always
 * written together with a correct complement.
 */
object Stm8OptionBytes {
    const val BASE = 0x4800
    const val SIZE = 0x80
    const val ROP_ON = 0xAA

    /** One option byte: where the value lives and where its complement lives (null = no complement, OPT0). */
    data class Def(val id: String, val name: String, val address: Int, val complement: Int?)

    /** A named group of bits inside one option byte. */
    data class Field(
        val def: Def,
        val name: String,
        val shift: Int,
        val width: Int,
        val description: String,
        /** Known values and their meaning; empty = show as a plain number. */
        val values: Map<Int, String> = emptyMap(),
        /** Shown in the confirmation dialog when this field is changed. */
        val warning: String? = null,
    ) {
        val mask: Int get() = (1 shl width) - 1
        fun extract(raw: Int): Int = (raw shr shift) and mask
        fun insert(raw: Int, v: Int): Int = (raw and (mask shl shift).inv() and 0xFF) or ((v and mask) shl shift)
    }

    val OPT0 = Def("OPT0", "Read-out protection", 0x4800, null)
    val OPT1 = Def("OPT1", "User boot code (UBC)", 0x4801, 0x4802)
    val OPT2 = Def("OPT2", "Alternate function remap (AFR)", 0x4803, 0x4804)
    val OPT3 = Def("OPT3", "Watchdog / LSI / HSI trim", 0x4805, 0x4806)
    val OPT4 = Def("OPT4", "Clock options", 0x4807, 0x4808)
    val OPT5 = Def("OPT5", "HSE start-up time", 0x4809, 0x480A)
    val OPT7 = Def("OPT7/BL", "Bootloader / wait states (part dependent)", 0x487E, 0x487F)

    val defs: List<Def> = listOf(OPT0, OPT1, OPT2, OPT3, OPT4, OPT5, OPT7)

    val fields: List<Field> = buildList {
        add(Field(OPT0, "ROP", 0, 8, "Read-out protection. 0xAA = ON: SWIM can no longer read the flash. Turning it OFF again " +
            "erases the whole flash and EEPROM.", mapOf(0x00 to "Off", ROP_ON to "ON (locks the chip)"),
            warning = "Read-out protection locks the chip. Removing it later erases all flash and EEPROM."))
        add(Field(OPT1, "UBC", 0, 8, "Size of the write-protected user boot code area, in 64-byte blocks (0 = none).",
            warning = "A non-zero UBC write-protects the first flash blocks: normal uploads will then fail."))
        for (i in 0..7) add(Field(OPT2, "AFR$i", i, 1, "Alternate function remap bit $i (which pins it moves is in the datasheet)."))
        add(Field(OPT3, "WWDG_HALT", 0, 1, "Window watchdog resets the chip when it halts."))
        add(Field(OPT3, "WWDG_HW", 1, 1, "Window watchdog always on (hardware controlled).",
            warning = "With a hardware watchdog on, the program must feed it or the chip resets in a loop."))
        add(Field(OPT3, "IWDG_HW", 2, 1, "Independent watchdog always on (hardware controlled).",
            warning = "With a hardware watchdog on, the program must feed it or the chip resets in a loop."))
        add(Field(OPT3, "LSI_EN", 3, 1, "Low-speed internal oscillator always on."))
        add(Field(OPT3, "HSITRIM", 4, 1, "HSI trimming register width: 0 = 3 bits, 1 = 4 bits."))
        add(Field(OPT4, "PRSC", 0, 2, "Auto-wake-up clock prescaler.",
            mapOf(0 to "16 MHz to 128 kHz", 2 to "8 MHz to 128 kHz", 3 to "4 MHz to 128 kHz")))
        add(Field(OPT4, "CKAWUSEL", 2, 1, "Auto-wake-up clock: 0 = LSI, 1 = HSE with prescaler."))
        add(Field(OPT4, "EXTCLK", 3, 1, "External clock: 0 = crystal on OSCIN/OSCOUT, 1 = clock signal on OSCIN.",
            warning = "Selecting an external clock the board does not provide can stop the chip from starting normally."))
        add(Field(OPT5, "HSECNT", 0, 8, "HSE crystal start-up delay in clock cycles.",
            mapOf(0x00 to "2048", 0xB4 to "128", 0xD2 to "8", 0xE1 to "0.5")))
        add(Field(OPT7, "RAW", 0, 8, "Raw value. Meaning depends on the part (bootloader option or flash wait states)."))
    }

    fun fieldsOf(def: Def): List<Field> = fields.filter { it.def == def }

    /** Factory state: value 0x00 with complement 0xFF for every pair, OPT0 = 0x00. */
    fun factory(): OptionBytes {
        var o = OptionBytes(ByteArray(SIZE))
        for (d in defs) o = o.withValue(d, 0x00)
        return o
    }
}

/** Immutable copy of the 0x80 option-byte area. */
class OptionBytes(raw: ByteArray) {
    private val raw: ByteArray = raw.copyOf(Stm8OptionBytes.SIZE)

    private fun at(address: Int): Int = raw[address - Stm8OptionBytes.BASE].toInt() and 0xFF

    fun value(def: Stm8OptionBytes.Def): Int = at(def.address)

    fun complementValue(def: Stm8OptionBytes.Def): Int? = def.complement?.let { at(it) }

    /** null = this byte has no complement (OPT0). */
    fun isConsistent(def: Stm8OptionBytes.Def): Boolean? =
        complementValue(def)?.let { it == (value(def).inv() and 0xFF) }

    val isReadProtected: Boolean get() = value(Stm8OptionBytes.OPT0) == Stm8OptionBytes.ROP_ON

    fun fieldValue(f: Stm8OptionBytes.Field): Int = f.extract(value(f.def))

    /** New copy with [def] set to [v] and its complement kept correct. */
    fun withValue(def: Stm8OptionBytes.Def, v: Int): OptionBytes {
        val b = raw.copyOf()
        b[def.address - Stm8OptionBytes.BASE] = v.toByte()
        def.complement?.let { b[it - Stm8OptionBytes.BASE] = (v.inv() and 0xFF).toByte() }
        return OptionBytes(b)
    }

    fun withField(f: Stm8OptionBytes.Field, v: Int): OptionBytes = withValue(f.def, f.insert(value(f.def), v))

    fun toByteArray(): ByteArray = raw.copyOf()

    /** Addresses whose byte differs, ascending: the exact list of bytes to write (value, then its complement). */
    fun changedAddresses(other: OptionBytes): List<Int> =
        (0 until Stm8OptionBytes.SIZE).filter { raw[it] != other.raw[it] }.map { it + Stm8OptionBytes.BASE }

    fun byteAt(address: Int): Int = at(address)

    /** Plain-language warnings for what changing [from] into this image does. */
    fun warningsComparedTo(from: OptionBytes): List<String> {
        val out = ArrayList<String>()
        for (f in Stm8OptionBytes.fields) {
            if (f.warning != null && fieldValue(f) != from.fieldValue(f)) {
                if (f.def == Stm8OptionBytes.OPT0 && !isReadProtected) {
                    out.add("Read-out protection is being switched OFF: the chip erases ALL flash and EEPROM.")
                } else if (f.def == Stm8OptionBytes.OPT0) {
                    out.add(f.warning)
                } else {
                    out.add("${f.name}: ${f.warning}")
                }
            }
        }
        return out.distinct()
    }

    override fun equals(other: Any?): Boolean = other is OptionBytes && raw.contentEquals(other.raw)
    override fun hashCode(): Int = raw.contentHashCode()

    companion object {
        /** Builds from the bytes read at 0x4800. Shorter input is padded with 0x00. */
        fun fromBytes(b: ByteArray): OptionBytes = OptionBytes(b)
    }
}
