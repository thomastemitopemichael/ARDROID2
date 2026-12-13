package com.example.ardroid.compiler

/**
 * One WCH CH32V/CH32X chip family: the compiler flags, the ch32fun define and the linker-script name.
 * Pure data, so it can be unit tested without Android.
 *
 * rv32ec code also runs on the RV32EMC parts (V004), so "ec" is used there and needs only the default multilib.
 * V20x/V10x/X035 use rv32imac; V30x have a hardware FPU and use rv32imafc/ilp32f (a separate multilib).
 */
data class Ch32vTarget(
    val prefix: String,          // lower case, matches the start of the MCU name, e.g. "ch32v003"
    val family: String,          // shown in boards and docs
    val march: String,
    val mabi: String,
    val cpuMhz: Int,
    val defines: List<String>,   // -D flags ch32fun looks at (the chip itself first)
) {
    val ldName: String get() = "$prefix.ld"
}

object Ch32vTargets {
    private const val EC = "rv32ec_zicsr"
    private const val IMAC = "rv32imac_zicsr"
    private const val IMAFC = "rv32imafc_zicsr"

    val all: List<Ch32vTarget> = listOf(
        Ch32vTarget("ch32v002", "CH32V002", EC, "ilp32e", 48, listOf("CH32V002", "CH32V00x")),
        Ch32vTarget("ch32v003", "CH32V003", EC, "ilp32e", 48, listOf("CH32V003")),
        Ch32vTarget("ch32v004", "CH32V004", EC, "ilp32e", 48, listOf("CH32V004", "CH32V00x")),
        Ch32vTarget("ch32v005", "CH32V005", IMAC, "ilp32", 48, listOf("CH32V005", "CH32V00x")),
        Ch32vTarget("ch32v006", "CH32V006", IMAC, "ilp32", 48, listOf("CH32V006", "CH32V00x")),
        Ch32vTarget("ch32v007", "CH32V007", IMAC, "ilp32", 48, listOf("CH32V007", "CH32V00x")),
        Ch32vTarget("ch32v103", "CH32V103", IMAC, "ilp32", 72, listOf("CH32V103", "CH32V10x")),
        Ch32vTarget("ch32v203", "CH32V203", IMAC, "ilp32", 144, listOf("CH32V203", "CH32V20x")),
        Ch32vTarget("ch32v208", "CH32V208", IMAC, "ilp32", 144, listOf("CH32V208", "CH32V20x")),
        Ch32vTarget("ch32v303", "CH32V303", IMAFC, "ilp32f", 144, listOf("CH32V303", "CH32V30x")),
        Ch32vTarget("ch32v305", "CH32V305", IMAFC, "ilp32f", 144, listOf("CH32V305", "CH32V30x")),
        Ch32vTarget("ch32v307", "CH32V307", IMAFC, "ilp32f", 144, listOf("CH32V307", "CH32V30x")),
        Ch32vTarget("ch32x035", "CH32X035", IMAC, "ilp32", 48, listOf("CH32X035", "CH32X03x")),
    )

    /** The default chip, used when an MCU name is not recognised. */
    val fallback: Ch32vTarget get() = all.first { it.prefix == "ch32v003" }

    fun forMcu(mcu: String): Ch32vTarget? {
        val m = mcu.lowercase()
        return all.firstOrNull { m.startsWith(it.prefix) }
    }

    /** ch32fun's TARGET_MCU value for a chip, e.g. "CH32V203". */
    fun targetMcuName(mcu: String): String = (forMcu(mcu) ?: fallback).family

    /** Names of the linker scripts the toolchain workflow has to produce (one per chip). */
    fun linkerScriptNames(): List<String> = all.map { it.ldName }
}
