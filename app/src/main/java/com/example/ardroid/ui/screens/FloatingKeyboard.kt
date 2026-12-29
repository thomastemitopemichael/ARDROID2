package com.example.ardroid.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.FormatIndentDecrease
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material.icons.filled.KeyboardCapslock
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.Opacity
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ardroid.editor.EditorKey
import com.example.ardroid.editor.KeyAction
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class Special { SelToggle, ShiftToggle }

private data class Kb(
    val label: String,
    val key: EditorKey? = null,
    val weight: Float = 1f,
    val repeat: Boolean = false,
    val special: Special? = null,
)

private fun act(label: String, a: KeyAction, weight: Float = 1f, repeat: Boolean = false) =
    Kb(label, EditorKey.Act(a), weight, repeat)

private fun ins(label: String, text: String = label, back: Int = 0, weight: Float = 1f) =
    Kb(label, EditorKey.Insert(text, back), weight)

private val LAYER_NAMES = listOf("NAV", "EDIT", "SYM", "ABC")
private val ALPHA_LEVELS = listOf(1f, 0.72f, 0.45f)

private fun navRows(): List<List<Kb>> = listOf(
    listOf(
        Kb("Sel", special = Special.SelToggle), act("Home", KeyAction.Home), act("↑", KeyAction.Up, repeat = true),
        act("End", KeyAction.End), act("PgUp", KeyAction.PageUp, repeat = true), act("⌫", KeyAction.Backspace, repeat = true),
    ),
    listOf(
        act("←Word", KeyAction.WordLeft, repeat = true), act("←", KeyAction.Left, repeat = true),
        act("↓", KeyAction.Down, repeat = true), act("→", KeyAction.Right, repeat = true),
        act("Word→", KeyAction.WordRight, repeat = true), act("PgDn", KeyAction.PageDown, repeat = true),
    ),
    listOf(
        act("Top", KeyAction.DocStart), act("Bottom", KeyAction.DocEnd), act("{ }↔", KeyAction.MatchBracket),
        act("↑Blk", KeyAction.BlockUp), act("Blk↓", KeyAction.BlockDown), act("⏎", KeyAction.Enter, repeat = true),
    ),
    listOf(
        act("Tab", KeyAction.Tab), act("⇤", KeyAction.Outdent), act("//", KeyAction.ToggleComment),
        act("SelLn", KeyAction.SelectLine), act("◂Find", KeyAction.PrevOccurrence), act("Find▸", KeyAction.NextOccurrence),
    ),
)

private fun editRows(): List<List<Kb>> = listOf(
    listOf(
        act("Undo", KeyAction.Undo), act("Redo", KeyAction.Redo), act("Copy", KeyAction.Copy),
        act("Cut", KeyAction.Cut), act("Paste", KeyAction.Paste), act("SelAll", KeyAction.SelectAll),
    ),
    listOf(
        act("Dup", KeyAction.DuplicateLine), act("DelLn", KeyAction.DeleteLine), act("Ln↑", KeyAction.MoveLineUp, repeat = true),
        act("Ln↓", KeyAction.MoveLineDown, repeat = true), act("//", KeyAction.ToggleComment), act("SelLn", KeyAction.SelectLine),
    ),
    listOf(
        Kb("Sel", special = Special.SelToggle), act("Del", KeyAction.DeleteForward, repeat = true),
        act("◂Find", KeyAction.PrevOccurrence), act("Find▸", KeyAction.NextOccurrence),
        act("Tab", KeyAction.Tab), act("⇤", KeyAction.Outdent),
    ),
    listOf(
        act("←", KeyAction.Left, repeat = true), act("↑", KeyAction.Up, repeat = true),
        act("↓", KeyAction.Down, repeat = true), act("→", KeyAction.Right, repeat = true),
        ins("␣", " ", weight = 1f), act("⌫", KeyAction.Backspace, repeat = true),
    ),
)

private fun symRows(): List<List<Kb>> = listOf(
    listOf(
        ins("{}", "{}", 1), ins("()", "()", 1), ins("[]", "[]", 1), ins("\"\"", "\"\"", 1),
        ins("''", "''", 1), ins(";"), ins(":"), ins("."),
    ),
    listOf(ins("{"), ins("}"), ins("("), ins(")"), ins("["), ins("]"), ins("<"), ins(">")),
    listOf(ins("="), ins("+"), ins("-"), ins("*"), ins("/"), ins("%"), ins("&"), ins("|")),
    listOf(ins("!"), ins("?"), ins("_"), ins("#"), ins(","), ins("\\"), ins("^"), ins("~")),
    listOf(
        ins("$"), ins("@"), ins("`"), act("Tab", KeyAction.Tab), ins("␣", " ", weight = 2f),
        act("⏎", KeyAction.Enter, repeat = true), act("⌫", KeyAction.Backspace, repeat = true),
    ),
)

private fun abcRows(shift: Boolean): List<List<Kb>> {
    fun letters(s: String) = s.map { c ->
        val ch = if (shift) c.uppercaseChar().toString() else c.toString()
        ins(ch)
    }
    return listOf(
        "1234567890".map { ins(it.toString()) },
        letters("qwertyuiop"),
        letters("asdfghjkl"),
        listOf(Kb("⇧", special = Special.ShiftToggle, weight = 1.4f)) + letters("zxcvbnm") +
            listOf(act("⌫", KeyAction.Backspace, weight = 1.4f, repeat = true)),
        listOf(
            ins("_"), ins(","), ins("␣", " ", weight = 4f), ins("."), act("⏎", KeyAction.Enter, weight = 1.4f, repeat = true),
        ),
    )
}

/**
 * Floating code keyboard: drag it by the title bar, resize it with the bottom-right corner, make it
 * see-through or collapse it. Keys are reported through [onKey] (key, selectionModeOn).
 */
@Composable
fun FloatingKeyboard(
    onKey: (EditorKey, Boolean) -> Unit,
    systemKeyboardHidden: Boolean,
    onToggleSystemKeyboard: () -> Unit,
    onClose: () -> Unit,
    pinned: Boolean = false,
    onTogglePin: () -> Unit = {},
) {
    val density = LocalDensity.current
    // Pinned = docked to the bottom of the editor: fixed place, does not cover the code, system keyboard stays away.
    BoxWithConstraints(modifier = if (pinned) Modifier.fillMaxWidth() else Modifier.fillMaxSize()) {
        val maxW = with(density) { maxWidth.toPx() }
        val maxH = with(density) { maxHeight.toPx() }
        val minW = with(density) { 250.dp.toPx() }
        val minH = with(density) { 150.dp.toPx() }
        val margin = with(density) { 12.dp.toPx() }

        var w by rememberSaveable { mutableStateOf(with(density) { 340.dp.toPx() }) }
        var h by rememberSaveable(pinned) { mutableStateOf(with(density) { (if (pinned) 230.dp else 250.dp).toPx() }) }
        var x by rememberSaveable { mutableStateOf(-1f) }
        var y by rememberSaveable { mutableStateOf(-1f) }
        var layer by rememberSaveable { mutableStateOf(0) }
        var alphaLevel by rememberSaveable { mutableStateOf(0) }
        var collapsed by rememberSaveable { mutableStateOf(false) }
        var selMode by remember { mutableStateOf(false) }
        var shift by remember { mutableStateOf(false) }

        // Keep the keyboard on screen whatever the container size (rotation, split screen).
        val widthPx = if (pinned) maxW else w.coerceIn(minOf(minW, maxW), maxW)
        val heightPx = h.coerceIn(minOf(minH, maxH), maxH)
        LaunchedEffect(maxW, maxH) {
            if (x < 0f) x = (maxW - widthPx - margin).coerceAtLeast(0f)
            if (y < 0f) y = (maxH - heightPx - margin).coerceAtLeast(0f)
        }
        val cx = x.coerceIn(0f, (maxW - widthPx).coerceAtLeast(0f))
        val cy = y.coerceIn(0f, (maxH - heightPx).coerceAtLeast(0f))
        val headerHeight = 36.dp

        val onKeyState by rememberUpdatedState(onKey)
        fun fire(key: EditorKey) {
            onKeyState(key, selMode)
            if (key is EditorKey.Insert && shift) shift = false
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            shadowElevation = 10.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
            modifier = (
                if (pinned) {
                    Modifier
                        .fillMaxWidth()
                        .height(if (collapsed) headerHeight else with(density) { heightPx.toDp() })
                } else {
                    Modifier
                        .offset { IntOffset(cx.roundToInt(), cy.roundToInt()) }
                        .size(
                            width = with(density) { widthPx.toDp() },
                            height = if (collapsed) headerHeight else with(density) { heightPx.toDp() },
                        )
                }
                ).graphicsLayer { alpha = if (pinned) 1f else ALPHA_LEVELS[alphaLevel] },
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // ---- Title bar: drag to move -------------------------------------------------
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(headerHeight)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
                            .pointerInput(maxW, maxH, widthPx, heightPx, pinned) {
                                if (!pinned) detectDragGestures { change, drag ->
                                    change.consume()
                                    x = (x + drag.x).coerceIn(0f, (maxW - widthPx).coerceAtLeast(0f))
                                    y = (y + drag.y).coerceIn(0f, (maxH - heightPx).coerceAtLeast(0f))
                                }
                            }
                            .padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Icon(
                            Icons.Default.DragHandle,
                            contentDescription = "Drag to move keyboard",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        LAYER_NAMES.forEachIndexed { i, name ->
                            Text(
                                text = name,
                                fontSize = 11.sp,
                                fontWeight = if (i == layer) FontWeight.Bold else FontWeight.Normal,
                                color = if (i == layer) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        layer = i
                                        collapsed = false
                                    }
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                            )
                        }
                        Box(modifier = Modifier.weight(1f))
                        HeaderIcon(
                            Icons.Default.PushPin,
                            if (pinned) "Unpin (float again)" else "Pin: dock at the bottom and keep the system keyboard away",
                            onTogglePin,
                            highlighted = pinned,
                        )
                        if (!pinned) {
                            HeaderIcon(
                                if (systemKeyboardHidden) Icons.Default.KeyboardHide else Icons.Default.Keyboard,
                                if (systemKeyboardHidden) "Use system keyboard" else "Hide system keyboard",
                                onToggleSystemKeyboard,
                                highlighted = systemKeyboardHidden,
                            )
                            HeaderIcon(Icons.Default.Opacity, "Change transparency", {
                                alphaLevel = (alphaLevel + 1) % ALPHA_LEVELS.size
                            })
                        }
                        HeaderIcon(
                            if (collapsed) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                            if (collapsed) "Expand keyboard" else "Collapse keyboard",
                            { collapsed = !collapsed },
                        )
                        HeaderIcon(Icons.Default.Close, "Close keyboard", onClose)
                    }

                    // ---- Keys --------------------------------------------------------------------
                    if (!collapsed) {
                        val rows = when (layer) {
                            0 -> navRows()
                            1 -> editRows()
                            2 -> symRows()
                            else -> abcRows(shift)
                        }
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(horizontal = 4.dp, vertical = 3.dp),
                        ) {
                            val rowH = maxHeight / rows.size
                            val maxCols = rows.maxOf { r -> r.sumOf { it.weight.toDouble() } }.toFloat()
                            val colW = maxWidth.value / maxCols
                            // Scale the labels with the key size so resizing the keyboard resizes the keys.
                            val fs = minOf(rowH.value * 0.38f, colW * 0.42f).coerceIn(8f, 22f).sp
                            Column(modifier = Modifier.fillMaxSize()) {
                                rows.forEach { row ->
                                    Row(modifier = Modifier.fillMaxWidth().height(rowH)) {
                                        row.forEach { k ->
                                            val active = (k.special == Special.SelToggle && selMode) ||
                                                (k.special == Special.ShiftToggle && shift)
                                            KeyButton(
                                                label = k.label,
                                                fontSize = fs,
                                                active = active,
                                                repeat = k.repeat,
                                                modifier = Modifier.weight(k.weight).fillMaxHeight(),
                                                onPress = {
                                                    when (k.special) {
                                                        Special.SelToggle -> selMode = !selMode
                                                        Special.ShiftToggle -> shift = !shift
                                                        null -> k.key?.let { fire(it) }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // ---- Resize handle (bottom-right corner) ----------------------------------------------
                if (!collapsed) {
                    val handleColor = MaterialTheme.colorScheme.primary
                    Canvas(
                        modifier = Modifier
                            .align(if (pinned) Alignment.TopEnd else Alignment.BottomEnd)
                            .size(26.dp)
                            .pointerInput(maxW, maxH, pinned) {
                                detectDragGestures { change, drag ->
                                    change.consume()
                                    if (pinned) {
                                        // docked: dragging the corner up makes the keyboard taller
                                        h = (h - drag.y).coerceIn(minOf(minH, maxH), maxH * 0.8f)
                                        return@detectDragGestures
                                    }
                                    w = (w + drag.x).coerceIn(minOf(minW, maxW), (maxW - x).coerceAtLeast(minOf(minW, maxW)))
                                    h = (h + drag.y).coerceIn(minOf(minH, maxH), (maxH - y).coerceAtLeast(minOf(minH, maxH)))
                                }
                            },
                    ) {
                        val p = Path().apply {
                            moveTo(size.width, size.height * 0.30f)
                            lineTo(size.width, size.height)
                            lineTo(size.width * 0.30f, size.height)
                            close()
                        }
                        drawPath(p, handleColor.copy(alpha = 0.85f))
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (highlighted) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurface)
    }
}

/** A key face with an icon: the symbol characters are missing or misdrawn in some phones' fonts. */
private data class Glyph(val icon: androidx.compose.ui.graphics.vector.ImageVector, val text: String = "", val iconFirst: Boolean = true)

private val GLYPHS: Map<String, Glyph> = mapOf(
    "↑" to Glyph(Icons.Default.ArrowUpward),
    "↓" to Glyph(Icons.Default.ArrowDownward),
    "←" to Glyph(Icons.AutoMirrored.Filled.ArrowBack),
    "→" to Glyph(Icons.AutoMirrored.Filled.ArrowForward),
    "⌫" to Glyph(Icons.AutoMirrored.Filled.Backspace),
    "⏎" to Glyph(Icons.AutoMirrored.Filled.KeyboardReturn),
    "⇤" to Glyph(Icons.AutoMirrored.Filled.FormatIndentDecrease),
    "␣" to Glyph(Icons.Default.SpaceBar),
    "⇧" to Glyph(Icons.Default.KeyboardCapslock),
    "←Word" to Glyph(Icons.AutoMirrored.Filled.ArrowBack, "Word"),
    "Word→" to Glyph(Icons.AutoMirrored.Filled.ArrowForward, "Word", iconFirst = false),
    "↑Blk" to Glyph(Icons.Default.ArrowUpward, "Blk"),
    "Blk↓" to Glyph(Icons.Default.ArrowDownward, "Blk", iconFirst = false),
    "Ln↑" to Glyph(Icons.Default.ArrowUpward, "Ln", iconFirst = false),
    "Ln↓" to Glyph(Icons.Default.ArrowDownward, "Ln", iconFirst = false),
    "◂Find" to Glyph(Icons.Default.ChevronLeft, "Find"),
    "Find▸" to Glyph(Icons.Default.ChevronRight, "Find", iconFirst = false),
    "{ }↔" to Glyph(Icons.Default.SwapHoriz, "{}", iconFirst = false),
)

/** A key that fires on touch-down (not on release, like a real keyboard) and auto-repeats while held if [repeat]. */
@Composable
private fun KeyButton(
    label: String,
    fontSize: androidx.compose.ui.unit.TextUnit,
    active: Boolean,
    repeat: Boolean,
    modifier: Modifier,
    onPress: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val onPressState by rememberUpdatedState(onPress)
    var pressed by remember { mutableStateOf(false) }
    val bg = when {
        active -> MaterialTheme.colorScheme.primary
        pressed -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.surface
    }
    Box(
        modifier = modifier
            .padding(1.5.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .pointerInput(repeat) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        onPressState()
                        val job = if (repeat) {
                            scope.launch {
                                delay(380)
                                while (true) {
                                    onPressState()
                                    delay(45)
                                }
                            }
                        } else null
                        tryAwaitRelease()
                        job?.cancel()
                        pressed = false
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
        val glyph = GLYPHS[label]
        val text: @Composable (String) -> Unit = {
            Text(
                text = it,
                fontSize = fontSize,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.Center,
                maxLines = 1,
                color = color,
            )
        }
        if (glyph == null) {
            text(label)
        } else {
            val iconSize = with(LocalDensity.current) { (fontSize * 1.25f).toDp() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!glyph.iconFirst) text(glyph.text)
                Icon(glyph.icon, contentDescription = label, modifier = Modifier.size(iconSize), tint = color)
                if (glyph.iconFirst && glyph.text.isNotEmpty()) text(glyph.text)
            }
        }
    }
}
