package com.example.ardroid.boardmanager

import org.json.JSONObject
import java.io.File

/** One choice of a board menu, e.g. id "opi" / label "OPI PSRAM". */
data class BoardMenuValue(val id: String, val label: String)

/** One board option (Arduino "menu"), e.g. PSRAM, Flash Size, Partition Scheme. */
data class BoardMenu(val id: String, val title: String, val values: List<BoardMenuValue>)

/** What the options dialog shows: the board's menus plus the currently selected value id per menu id. */
data class BoardOptionsState(
    val boardName: String,
    val menus: List<BoardMenu>,
    val selections: Map<String, String>,
)

/**
 * Arduino `boards.txt` menu handling.
 *
 *   menu.PSRAM=PSRAM                                  <- menu title
 *   esp32s3.menu.PSRAM.disabled=Disabled              <- a value of the menu
 *   esp32s3.menu.PSRAM.opi=OPI PSRAM
 *   esp32s3.menu.PSRAM.opi.build.psram_type=opi       <- property override applied when that value is chosen
 *
 * The first value of every menu is the default, exactly like the Arduino IDE.
 */
object BoardOptions {

    fun parseMenus(kv: Map<String, String>, boardKey: String): List<BoardMenu> {
        val prefix = "$boardKey.menu."
        val order = linkedMapOf<String, MutableList<BoardMenuValue>>()
        for ((key, value) in kv) {
            if (!key.startsWith(prefix)) continue
            val parts = key.removePrefix(prefix).split('.')
            // "<menuId>.<valueId>" is a value label; longer keys are property overrides of a value.
            if (parts.size == 2) {
                order.getOrPut(parts[0]) { mutableListOf() }.add(BoardMenuValue(parts[1], value))
            }
        }
        return order.map { (menuId, values) ->
            BoardMenu(id = menuId, title = kv["menu.$menuId"] ?: menuId, values = values)
        }
    }

    /** Default selection (first value) for every menu, overlaid with the user's [saved] choices when still valid. */
    fun resolveSelections(menus: List<BoardMenu>, saved: Map<String, String>): Map<String, String> =
        menus.associate { m ->
            m.id to (saved[m.id]?.takeIf { v -> m.values.any { it.id == v } } ?: m.values.first().id)
        }

    /**
     * boards.txt properties with the selected menu values applied: for every menu, the keys
     * "<board>.menu.<menu>.<value>.<prop>" are copied over "<board>.<prop>".
     */
    fun effectiveKv(kv: Map<String, String>, boardKey: String, saved: Map<String, String>): Map<String, String> {
        val menus = parseMenus(kv, boardKey)
        if (menus.isEmpty()) return kv
        val selections = resolveSelections(menus, saved)
        val result = LinkedHashMap(kv)
        for (menu in menus) {
            val sel = selections[menu.id] ?: continue
            val prefix = "$boardKey.menu.${menu.id}.$sel."
            for ((key, value) in kv) {
                if (key.startsWith(prefix)) result["$boardKey.${key.removePrefix(prefix)}"] = value
            }
        }
        return result
    }
}

/** Per-project board option choices, kept in a hidden file inside the project folder (not shown, not compiled). */
object BoardOptionsStore {
    private const val FILE_NAME = ".ardroid_board_options.json"

    fun load(projectRoot: File, boardId: String): Map<String, String> {
        val file = File(projectRoot, FILE_NAME)
        if (!file.isFile) return emptyMap()
        return runCatching {
            val obj = JSONObject(file.readText())
            val options = obj.optJSONObject("options")
            if (obj.optString("board") != boardId || options == null) {
                emptyMap()
            } else {
                options.keys().asSequence().associateWith { options.getString(it) }
            }
        }.getOrDefault(emptyMap())
    }

    fun save(projectRoot: File, boardId: String, selections: Map<String, String>) {
        val options = JSONObject()
        selections.forEach { (k, v) -> options.put(k, v) }
        val obj = JSONObject().put("board", boardId).put("options", options)
        File(projectRoot, FILE_NAME).writeText(obj.toString(2))
    }
}
