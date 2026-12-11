package com.example.ardroid.stm8

/** Memory map and flash registers of one STM8S part. All STM8S share the register addresses below. */
data class Stm8Device(
    val mcu: String,
    val flashStart: Int,
    val flashSize: Int,
    val ramSize: Int,
    val eepromStart: Int,
    val eepromSize: Int,
    val blockSize: Int,
) {
    val flashEnd: Int get() = flashStart + flashSize

    companion object {
        const val CLK_CKDIVR = 0x50C6
        const val FLASH_CR2 = 0x505B
        const val FLASH_NCR2 = 0x505C
        const val FLASH_IAPSR = 0x505F
        const val FLASH_PUKR = 0x5062
        const val FLASH_DUKR = 0x5064
        const val SWIM_CSR = 0x7F80
        const val DM_CSR2 = 0x7F99

        val S003F3 = Stm8Device("stm8s003f3", 0x8000, 8 * 1024, 1024, 0x4000, 128, 64)
        val S103F3 = Stm8Device("stm8s103f3", 0x8000, 8 * 1024, 1024, 0x4000, 640, 64)
        val S105K4 = Stm8Device("stm8s105k4", 0x8000, 16 * 1024, 2048, 0x4000, 1024, 128)

        val all = listOf(S003F3, S103F3, S105K4)

        fun forMcu(mcu: String): Stm8Device? = all.firstOrNull { it.mcu.equals(mcu, ignoreCase = true) }
    }
}
