package com.example.ardroid.extensions

import com.example.ardroid.core.model.PlatformFamily

/** One thing an extension adds to the app (shown as "Adds: ..." on the Extensions screen). */
data class ExtensionFeature(val label: String)

/** A section an extension shows on the Extensions screen once it is switched on. */
data class ExtensionScreen(val id: String, val title: String)

data class Extension(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val features: List<ExtensionFeature>,
    val screens: List<ExtensionScreen>,
    /** Board families that are only offered while this extension is switched on. */
    val families: Set<PlatformFamily> = emptySet(),
    val enabledByDefault: Boolean = false,
)

/** The optional features of the app. The AVR, ESP32 and Pico support is built in; STM8 is an extension. */
object ExtensionRegistry {
    const val STM8_ID = "stm8"
    const val CH32V_ID = "ch32v"
    const val FRAMEWORK_TEST_ID = "framework-test"

    val all: List<Extension> = listOf(
        Extension(
            id = STM8_ID,
            name = "STM8 (SDCC + ST-Link)",
            version = "1.0",
            description = "Compile C for STM8S boards with the bundled SDCC and flash them through an ST-Link V2 over SWIM.",
            features = listOf(
                ExtensionFeature("STM8 boards"),
                ExtensionFeature("SDCC C compiler"),
                ExtensionFeature("ST-Link SWIM upload"),
            ),
            screens = listOf(ExtensionScreen("$STM8_ID/tools", "STM8 tools")),
            families = setOf(PlatformFamily.STM8),
            enabledByDefault = true,
        ),
        Extension(
            id = CH32V_ID,
            name = "CH32V (RISC-V + ch32fun)",
            version = "0.1",
            description = "Compile C for WCH CH32V003 boards with a bundled RISC-V GCC (rv32ec) and the ch32fun library, and flash them through a WCH-LinkE with the bundled minichlink.",
            features = listOf(
                ExtensionFeature("CH32V003 boards"),
                ExtensionFeature("RISC-V GCC (rv32ec) + ch32fun"),
                ExtensionFeature("Build to .hex and .bin"),
                ExtensionFeature("WCH-LinkE upload and printf terminal"),
            ),
            screens = listOf(ExtensionScreen("$CH32V_ID/tools", "CH32V tools (WCH-LinkE)")),
            families = setOf(PlatformFamily.CH32V),
            enabledByDefault = true,
        ),
        Extension(
            id = FRAMEWORK_TEST_ID,
            name = "Framework test",
            version = "1.0",
            description = "Checks that programs bundled inside the APK can be started on this device.",
            features = listOf(ExtensionFeature("Bundled tool self-test")),
            screens = listOf(ExtensionScreen("$FRAMEWORK_TEST_ID/tools", "Bundled tool test")),
        ),
    )

    fun defaultEnabledIds(): Set<String> = all.filter { it.enabledByDefault }.map { it.id }.toSet()

    /** Families that belong to an extension are available only while it is on; all other families always are. */
    fun isFamilyAvailable(family: PlatformFamily, enabledIds: Set<String>): Boolean {
        val owners = all.filter { family in it.families }
        return owners.isEmpty() || owners.any { it.id in enabledIds }
    }
}
