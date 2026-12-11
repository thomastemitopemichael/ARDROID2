package com.example.ardroid.compiler

/**
 * Turns the engine's tagged log lines into readable, ArduinoDroid-style compile stages, e.g.
 * "Analyzing sketch dependencies ...", "✓ Compiling sketch.cpp", "✓ Creating partition table ...".
 * Returns null for lines that should be shown unchanged (errors, compiler messages, ...).
 */
object BuildStages {
    private val lib = Regex("""^\[LIB] Resolved <([^>]+)> -> (.+?)(?: v\S+| \(bundled.*\))?$""")
    private val unitsLine = Regex("""^\[CC] Compiling (\d+) sketch""")
    private val ccFile = Regex("""^\[CC] (\S+\.(?:c|cpp|cxx|s|S))\s*$""")
    private val coreCount = Regex("""^\[CORE] Compiling (\d+) """)
    private val platformTxt = Regex("""^\[CORE] Loaded platform\.txt: .*/([^/]+)/platform\.txt""")
    private val ar = Regex("""^\[AR] Archiving core\.a""")
    private val ld = Regex("""^\[LD] Linking (\S+)""")
    private val img = Regex("""^\[IMG] Generated (\S+) \((\d+) bytes""")
    private val part = Regex("""^\[PART] Built (\S+) \((\d+) bytes\) from (\S+)""")
    private val bootApp0 = Regex("""^\[PART] Copied boot_app0""")
    private val boot = Regex("""^\[BOOT] Built (\S+) \((\d+) bytes\) from (\S+)""")
    private val size = Regex("""^\[SIZE] (.*)$""")
    private val config = Regex("""^\[ESP32] Config: (.*)$""")

    fun translate(line: String): String? {
        val t = line.trim()
        if (t.startsWith("[PREPROC] Generated")) return "Analyzing sketch dependencies ..."
        lib.find(t)?.let { return "\u2713 Using library ${it.groupValues[2]} (from <${it.groupValues[1]}>)" }
        unitsLine.find(t)?.let { return "Compiling sketch and libraries (${it.groupValues[1]} files) ..." }
        ccFile.find(t)?.let { return "\u2713 Compiling ${it.groupValues[1]}" }
        platformTxt.find(t)?.let { return "\u2713 Using board core ${it.groupValues[1]}" }
        coreCount.find(t)?.let { return "Compiling core (${it.groupValues[1]} files) ..." }
        if (ar.containsMatchIn(t)) return "\u2713 Archiving built core (core.a)"
        ld.find(t)?.let {
            val name = it.groupValues[1]
            return if (name.endsWith(".elf")) "Generating ELF file $name ..." else "Linking $name ..."
        }
        img.find(t)?.let {
            val name = it.groupValues[1]
            val bytes = it.groupValues[2]
            return when {
                name.endsWith(".hex") -> "\u2713 Creating HEX file $name ($bytes bytes)"
                name.endsWith(".uf2") -> "\u2713 Creating UF2 file $name ($bytes bytes)"
                // Only ESP32 app images are flashed at 0x10000.
                else -> "\u2713 Creating BIN file $name ($bytes bytes), flashed at 0x10000"
            }
        }
        part.find(t)?.let { return "\u2713 Creating partition table ${it.groupValues[1]} from ${it.groupValues[3]} (${it.groupValues[2]} bytes), flashed at 0x8000" }
        if (bootApp0.containsMatchIn(t)) return "\u2713 Copying boot_app0.bin (0xe000)"
        boot.find(t)?.let { return "\u2713 Creating bootloader ${it.groupValues[1]} from ${it.groupValues[3]} (${it.groupValues[2]} bytes)" }
        size.find(t)?.let { return it.groupValues[1] }
        config.find(t)?.let { return "Board configuration: ${it.groupValues[1]}" }
        return null
    }
}
