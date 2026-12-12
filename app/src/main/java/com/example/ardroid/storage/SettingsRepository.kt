package com.example.ardroid.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.example.ardroid.extensions.ExtensionRegistry
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.ardroidPrefs: DataStore<Preferences> by preferencesDataStore(name = "ardroid_settings")

data class IdeSettings(
    val darkTheme: Boolean = true,
    val editorFontSizeSp: Int = 14,
    /** Whole-app zoom in percent (smaller icons, text and spacing = more room for the editor). */
    val uiScalePercent: Int = 100,
    val tabSize: Int = 4,
    val showLineNumbers: Boolean = true,
    val autoSave: Boolean = true,
    val autoIndent: Boolean = true,
    val showCompileStages: Boolean = true,
    val serialBaudRate: Int = 115200,
    /** AVR (STK500v1) upload baud; 0 = automatic fallback across 115200 / 57600 / 19200. */
    val avrUploadBaud: Int = 0,
    val serialFontSizeSp: Int = 13,
    val serialShowTimestamps: Boolean = true,
    val serialAutoScroll: Boolean = true,
    val serialSendNewline: Boolean = true,
    val lastProjectId: String = "",
    val customToolchainDir: String = "",
    val verifiedToolchains: Map<String, String> = emptyMap(),
    /** Ids of the extensions the user switched on (see ExtensionRegistry). */
    val enabledExtensions: Set<String> = ExtensionRegistry.defaultEnabledIds(),
) {
    companion object {
        const val UI_SCALE_MIN = 60
        const val UI_SCALE_MAX = 130
    }
}

class SettingsRepository(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val EDITOR_FONT_SIZE = intPreferencesKey("editor_font_size")
        val UI_SCALE = intPreferencesKey("ui_scale_percent")
        val TAB_SIZE = intPreferencesKey("tab_size")
        val LINE_NUMBERS = booleanPreferencesKey("show_line_numbers")
        val AUTO_SAVE = booleanPreferencesKey("auto_save")
        val AUTO_INDENT = booleanPreferencesKey("auto_indent")
        val SHOW_COMPILE_STAGES = booleanPreferencesKey("show_compile_stages")
        val SERIAL_BAUD = intPreferencesKey("serial_baud")
        val AVR_UPLOAD_BAUD = intPreferencesKey("avr_upload_baud")
        val SERIAL_FONT_SIZE = intPreferencesKey("serial_font_size")
        val SERIAL_TIMESTAMPS = booleanPreferencesKey("serial_timestamps")
        val SERIAL_AUTO_SCROLL = booleanPreferencesKey("serial_auto_scroll")
        val SERIAL_NEWLINE = booleanPreferencesKey("serial_newline")
        val LAST_PROJECT_ID = stringPreferencesKey("last_project_id")
        val CUSTOM_TOOLCHAIN_DIR = stringPreferencesKey("custom_toolchain_dir")
        val VERIFIED_TOOLCHAINS_JSON = stringPreferencesKey("verified_toolchains_json")
        val ENABLED_EXTENSIONS = stringSetPreferencesKey("enabled_extensions")
        val FOLD_STATE_JSON = stringPreferencesKey("code_fold_state_json")
    }

    val settingsFlow: Flow<IdeSettings> = context.ardroidPrefs.data.map { prefs ->
        val verifiedMap = prefs[Keys.VERIFIED_TOOLCHAINS_JSON]?.let { raw ->
            runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrNull()
        }.orEmpty()
        IdeSettings(
            darkTheme = prefs[Keys.DARK_THEME] ?: true,
            editorFontSizeSp = prefs[Keys.EDITOR_FONT_SIZE] ?: 14,
            uiScalePercent = (prefs[Keys.UI_SCALE] ?: 100).coerceIn(IdeSettings.UI_SCALE_MIN, IdeSettings.UI_SCALE_MAX),
            tabSize = prefs[Keys.TAB_SIZE] ?: 4,
            showLineNumbers = prefs[Keys.LINE_NUMBERS] ?: true,
            autoSave = prefs[Keys.AUTO_SAVE] ?: true,
            autoIndent = prefs[Keys.AUTO_INDENT] ?: true,
            showCompileStages = prefs[Keys.SHOW_COMPILE_STAGES] ?: true,
            serialBaudRate = prefs[Keys.SERIAL_BAUD] ?: 115200,
            avrUploadBaud = prefs[Keys.AVR_UPLOAD_BAUD] ?: 0,
            serialFontSizeSp = prefs[Keys.SERIAL_FONT_SIZE] ?: 13,
            serialShowTimestamps = prefs[Keys.SERIAL_TIMESTAMPS] ?: true,
            serialAutoScroll = prefs[Keys.SERIAL_AUTO_SCROLL] ?: true,
            serialSendNewline = prefs[Keys.SERIAL_NEWLINE] ?: true,
            lastProjectId = prefs[Keys.LAST_PROJECT_ID] ?: "",
            customToolchainDir = prefs[Keys.CUSTOM_TOOLCHAIN_DIR] ?: "",
            verifiedToolchains = verifiedMap,
            enabledExtensions = prefs[Keys.ENABLED_EXTENSIONS] ?: ExtensionRegistry.defaultEnabledIds(),
        )
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.ardroidPrefs.edit { it[Keys.DARK_THEME] = enabled }
    }

    suspend fun setUiScalePercent(percent: Int) {
        context.ardroidPrefs.edit { it[Keys.UI_SCALE] = percent.coerceIn(IdeSettings.UI_SCALE_MIN, IdeSettings.UI_SCALE_MAX) }
    }

    suspend fun setEditorFontSize(sizeSp: Int) {
        context.ardroidPrefs.edit { it[Keys.EDITOR_FONT_SIZE] = sizeSp.coerceIn(10, 26) }
    }

    suspend fun setTabSize(size: Int) {
        context.ardroidPrefs.edit { it[Keys.TAB_SIZE] = size.coerceIn(2, 8) }
    }

    suspend fun setShowLineNumbers(show: Boolean) {
        context.ardroidPrefs.edit { it[Keys.LINE_NUMBERS] = show }
    }

    suspend fun setAutoSave(enabled: Boolean) {
        context.ardroidPrefs.edit { it[Keys.AUTO_SAVE] = enabled }
    }

    suspend fun setAutoIndent(enabled: Boolean) {
        context.ardroidPrefs.edit { it[Keys.AUTO_INDENT] = enabled }
    }

    suspend fun setShowCompileStages(enabled: Boolean) {
        context.ardroidPrefs.edit { it[Keys.SHOW_COMPILE_STAGES] = enabled }
    }

    suspend fun setSerialBaudRate(baud: Int) {
        context.ardroidPrefs.edit { it[Keys.SERIAL_BAUD] = baud }
    }

    suspend fun setAvrUploadBaud(baud: Int) {
        context.ardroidPrefs.edit { it[Keys.AVR_UPLOAD_BAUD] = baud.coerceAtLeast(0) }
    }

    suspend fun setSerialFontSize(sizeSp: Int) {
        context.ardroidPrefs.edit { it[Keys.SERIAL_FONT_SIZE] = sizeSp.coerceIn(10, 24) }
    }

    suspend fun setSerialShowTimestamps(show: Boolean) {
        context.ardroidPrefs.edit { it[Keys.SERIAL_TIMESTAMPS] = show }
    }

    suspend fun setSerialAutoScroll(autoScroll: Boolean) {
        context.ardroidPrefs.edit { it[Keys.SERIAL_AUTO_SCROLL] = autoScroll }
    }

    suspend fun setSerialSendNewline(newline: Boolean) {
        context.ardroidPrefs.edit { it[Keys.SERIAL_NEWLINE] = newline }
    }

    suspend fun setLastProjectId(projectId: String) {
        context.ardroidPrefs.edit { it[Keys.LAST_PROJECT_ID] = projectId }
    }

    suspend fun setCustomToolchainDir(path: String) {
        context.ardroidPrefs.edit { it[Keys.CUSTOM_TOOLCHAIN_DIR] = path.trim() }
    }

    suspend fun setExtensionEnabled(id: String, enabled: Boolean) {
        context.ardroidPrefs.edit { prefs ->
            val current = (prefs[Keys.ENABLED_EXTENSIONS] ?: ExtensionRegistry.defaultEnabledIds()).toMutableSet()
            if (enabled) current.add(id) else current.remove(id)
            prefs[Keys.ENABLED_EXTENSIONS] = current
        }
    }

    suspend fun recordVerifiedToolchainCompilation(toolchainId: String, summary: String) {
        context.ardroidPrefs.edit { prefs ->
            val current = prefs[Keys.VERIFIED_TOOLCHAINS_JSON]?.let { raw ->
                runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrNull()
            }.orEmpty().toMutableMap()
            current[toolchainId] = summary
            prefs[Keys.VERIFIED_TOOLCHAINS_JSON] = json.encodeToString(current)
        }
    }

    suspend fun clearVerifiedToolchainCompilation(toolchainId: String) {
        context.ardroidPrefs.edit { prefs ->
            val current = prefs[Keys.VERIFIED_TOOLCHAINS_JSON]?.let { raw ->
                runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrNull()
            }.orEmpty().toMutableMap()
            if (current.remove(toolchainId) != null) {
                prefs[Keys.VERIFIED_TOOLCHAINS_JSON] = json.encodeToString(current)
            }
        }
    }

    // --- Code folding, remembered per project file across restarts ---

    private fun decodeFolds(raw: String?): Map<String, List<Int>> =
        raw?.let { runCatching { json.decodeFromString<Map<String, List<Int>>>(it) }.getOrNull() }.orEmpty()

    /** Collapsed fold start lines last saved for [key] (see [foldKey]); empty when none. */
    suspend fun loadFolds(key: String): Set<Int> {
        val prefs = context.ardroidPrefs.data.first()
        return decodeFolds(prefs[Keys.FOLD_STATE_JSON])[key].orEmpty().toSet()
    }

    suspend fun saveFolds(key: String, collapsedStartLines: Set<Int>) {
        context.ardroidPrefs.edit { prefs ->
            val current = LinkedHashMap(decodeFolds(prefs[Keys.FOLD_STATE_JSON]))
            current.remove(key) // re-insert last so the most recently folded files are kept when trimming
            if (collapsedStartLines.isNotEmpty()) current[key] = collapsedStartLines.sorted()
            while (current.size > MAX_FOLD_FILES) current.remove(current.keys.first())
            prefs[Keys.FOLD_STATE_JSON] = json.encodeToString(current as Map<String, List<Int>>)
        }
    }

    companion object {
        private const val MAX_FOLD_FILES = 2000
        fun foldKey(projectId: String, relativePath: String) = "$projectId|$relativePath"
    }
}
