package com.example.ardroid.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.PlatformFamily

/**
 * Boards as a collapsible tree: platform family -> (ESP32 only) chip -> boards.
 * "Espressif ESP32" expands to ESP32, ESP32-S2, ESP32-S3, ESP32-C3 ... and each of those lists its boards.
 */
sealed interface BoardRow {
    data class Header(val key: String, val title: String, val count: Int, val level: Int, val expanded: Boolean) : BoardRow
    data class Item(val board: BoardSpec, val level: Int) : BoardRow
}

/** "esp32s3" -> "ESP32-S3", "esp32" -> "ESP32", anything else is upper-cased. */
internal fun mcuLabel(mcu: String): String {
    val m = mcu.lowercase()
    val match = Regex("^esp32([a-z]\\d+)$").matchEntire(m)
    return when {
        match != null -> "ESP32-" + match.groupValues[1].uppercase()
        else -> m.uppercase()
    }
}

private fun mcuOrder(mcu: String): String = if (mcu.equals("esp32", true)) "0" else "1$mcu"

internal fun familyKey(f: PlatformFamily) = "f:${f.name}"
internal fun chipKey(f: PlatformFamily, mcu: String) = "m:${f.name}:${mcu.lowercase()}"

/** Keys of the groups that contain [board], used to open the target board's group first. */
internal fun groupKeysFor(board: BoardSpec?): Set<String> =
    if (board == null) emptySet() else setOf(familyKey(board.family), chipKey(board.family, board.mcu))

internal fun buildBoardRows(boards: List<BoardSpec>, expanded: Set<String>, forceExpand: Boolean): List<BoardRow> {
    val rows = mutableListOf<BoardRow>()
    for (family in PlatformFamily.entries) {
        val inFamily = boards.filter { it.family == family }
        if (inFamily.isEmpty()) continue
        val fKey = familyKey(family)
        val fOpen = forceExpand || fKey in expanded
        rows += BoardRow.Header(fKey, family.displayName, inFamily.size, 0, fOpen)
        if (!fOpen) continue
        if (family == PlatformFamily.ESP32) {
            inFamily.groupBy { it.mcu.lowercase() }.toSortedMap(compareBy { mcuOrder(it) }).forEach { (mcu, list) ->
                val cKey = chipKey(family, mcu)
                val cOpen = forceExpand || cKey in expanded
                rows += BoardRow.Header(cKey, mcuLabel(mcu), list.size, 1, cOpen)
                if (cOpen) list.sortedBy { it.name.lowercase() }.forEach { rows += BoardRow.Item(it, 2) }
            }
        } else {
            inFamily.sortedBy { it.name.lowercase() }.forEach { rows += BoardRow.Item(it, 1) }
        }
    }
    return rows
}

internal fun Set<String>.toggled(key: String): Set<String> = if (key in this) this - key else this + key

/** Grouped board chooser for the editor toolbar. */
@Composable
fun GroupedBoardMenu(
    expandedMenu: Boolean,
    boards: List<BoardSpec>,
    activeBoard: BoardSpec?,
    onDismiss: () -> Unit,
    onSelect: (BoardSpec) -> Unit,
) {
    // Every time the menu opens, all groups start collapsed; the current board's groups are only highlighted.
    var open by remember(expandedMenu) { mutableStateOf(emptySet<String>()) }
    val current = groupKeysFor(activeBoard)
    DropdownMenu(expanded = expandedMenu, onDismissRequest = onDismiss) {
        // DropdownMenu scrolls on its own; the explicit column keeps long trees usable on small phones.
        val rows = buildBoardRows(boards, open, forceExpand = false)
        for (row in rows) {
            when (row) {
                is BoardRow.Header -> DropdownMenuItem(
                    text = {
                        Row(
                            modifier = Modifier.padding(start = (row.level * 12).dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (row.expanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight,
                                contentDescription = if (row.expanded) "Collapse" else "Expand",
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "${row.title} (${row.count})",
                                fontWeight = FontWeight.SemiBold,
                                color = if (row.key in current) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    },
                    onClick = { open = open.toggled(row.key) },
                )
                is BoardRow.Item -> DropdownMenuItem(
                    text = {
                        Text(
                            row.board.name,
                            modifier = Modifier.padding(start = (row.level * 12 + 20).dp),
                            color = if (row.board.id == activeBoard?.id) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    onClick = { onSelect(row.board) },
                )
            }
        }
    }
}
