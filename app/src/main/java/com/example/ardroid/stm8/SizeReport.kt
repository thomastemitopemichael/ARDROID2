package com.example.ardroid.stm8

enum class MemRegion(val label: String) { FLASH("Flash"), RAM("RAM"), EEPROM("EEPROM"), OTHER("Other") }

/** One `Area` line of an aslink map file. */
data class MapArea(val name: String, val address: Int, val size: Int, val attributes: String)

/** A global symbol; [estimatedSize] is the distance to the next symbol in the same area (the map has no sizes). */
data class MapSymbol(val area: String, val address: Int, val name: String, val module: String, val estimatedSize: Int)

data class MapReport(val areas: List<MapArea>, val symbols: List<MapSymbol>)

/** Parser for the `.map` file SDCC's linker (aslink) writes next to the .ihx. */
object MapParser {
    private val areaRegex = Regex("""^(\.\s+\.ABS\.|\S+)\s+([0-9A-Fa-f]{8})\s+([0-9A-Fa-f]{8})\s+=\s+(\d+)\.\s+bytes\s+\((.*)\)\s*$""")
    private val symbolRegex = Regex("""^\s+([0-9A-Fa-f]{8})\s+(\S+)\s+(\S+)\s*$""")

    fun parse(text: String): MapReport {
        val areas = ArrayList<MapArea>()
        val raw = ArrayList<Triple<String, Int, Pair<String, String>>>() // area, address, (name, module)
        var current: String? = null
        for (line in text.lineSequence()) {
            val a = areaRegex.matchEntire(line.trimEnd())
            if (a != null) {
                val name = if (a.groupValues[1].endsWith(".ABS.")) ".ABS." else a.groupValues[1]
                areas.add(MapArea(name, a.groupValues[2].toLong(16).toInt(), a.groupValues[4].toInt(), a.groupValues[5]))
                current = name
                continue
            }
            val s = symbolRegex.matchEntire(line)
            if (s != null && current != null) {
                val name = s.groupValues[2]
                // s_AREA / l_AREA are linker-generated start/length markers, not user symbols.
                if (name.startsWith("s_") || name.startsWith("l_") || name.startsWith(".")) continue
                raw.add(Triple(current, s.groupValues[1].toLong(16).toInt(), name to s.groupValues[3]))
            }
        }
        val symbols = ArrayList<MapSymbol>()
        for (area in areas) {
            val inArea = raw.filter { it.first == area.name }.sortedBy { it.second }
            for ((i, t) in inArea.withIndex()) {
                val next = inArea.drop(i + 1).firstOrNull { it.second > t.second }?.second ?: (area.address + area.size)
                symbols.add(MapSymbol(area.name, t.second, t.third.first, t.third.second, maxOf(0, next - t.second)))
            }
        }
        return MapReport(areas, symbols)
    }
}

data class AreaRow(val name: String, val region: MemRegion, val address: Int, val size: Int)

data class SizeSummary(
    val flashUsed: Int,
    val flashTotal: Int,
    /** Static RAM (variables) from the map, without the stack area; null without a map. */
    val ramStatic: Int?,
    val stackReserve: Int?,
    val ramTotal: Int,
    val areas: List<AreaRow>,
    val biggestSymbols: List<MapSymbol>,
) {
    val flashPercent: Int get() = if (flashTotal == 0) 0 else (flashUsed * 100L / flashTotal).toInt()
    val ramPercent: Int? get() = ramStatic?.let { if (ramTotal == 0) 0 else ((it + (stackReserve ?: 0)) * 100L / ramTotal).toInt() }
}

object SizeReport {
    fun regionOf(device: Stm8Device, address: Int): MemRegion = when {
        address >= device.flashStart && address < device.flashEnd -> MemRegion.FLASH
        address >= device.eepromStart && address < device.eepromStart + device.eepromSize -> MemRegion.EEPROM
        address >= 0 && address < device.ramSize -> MemRegion.RAM
        else -> MemRegion.OTHER
    }

    /** [image] gives the exact flash bytes; [map] adds RAM use, the per-area table and the biggest symbols. */
    fun build(device: Stm8Device, image: IntelHexImage?, map: MapReport?, topSymbols: Int = 15): SizeSummary {
        val rows = map?.areas.orEmpty().filter { it.size > 0 }.map { AreaRow(it.name, regionOf(device, it.address), it.address, it.size) }
        val flashFromMap = rows.filter { it.region == MemRegion.FLASH }.sumOf { it.size }
        val flashUsed = image?.takeIf { !it.isEmpty }?.totalBytes ?: flashFromMap
        val ramRows = rows.filter { it.region == MemRegion.RAM }
        val stack = ramRows.filter { it.name == "SSEG" }.sumOf { it.size }
        val statics = ramRows.filter { it.name != "SSEG" }.sumOf { it.size }
        val big = map?.symbols.orEmpty()
            .filter { regionOf(device, it.address) == MemRegion.FLASH && it.estimatedSize > 0 }
            .sortedByDescending { it.estimatedSize }
            .take(topSymbols)
        return SizeSummary(
            flashUsed = flashUsed,
            flashTotal = device.flashSize,
            ramStatic = if (map == null) null else statics,
            stackReserve = if (map == null) null else stack,
            ramTotal = device.ramSize,
            areas = rows.sortedBy { it.address },
            biggestSymbols = big,
        )
    }
}
