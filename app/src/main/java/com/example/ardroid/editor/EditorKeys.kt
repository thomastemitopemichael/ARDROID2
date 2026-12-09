package com.example.ardroid.editor

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** Navigation / editing actions the floating keyboard can trigger. */
enum class KeyAction {
    Left, Right, Up, Down, Home, End, WordLeft, WordRight, DocStart, DocEnd, PageUp, PageDown,
    BlockUp, BlockDown, MatchBracket, NextOccurrence, PrevOccurrence,
    Backspace, DeleteForward, Enter, Tab, Outdent,
    DeleteLine, DuplicateLine, MoveLineUp, MoveLineDown, ToggleComment,
    SelectLine, SelectAll,
    // Handled by the editor pane itself (clipboard / view-model undo stack):
    Copy, Cut, Paste, Undo, Redo,
}

sealed interface EditorKey {
    /** Insert [text]; the caret ends [cursorBack] characters before the end of the inserted text. */
    data class Insert(val text: String, val cursorBack: Int = 0) : EditorKey

    data class Act(val action: KeyAction) : EditorKey
}

/** One key press queued for the editor. [extendSelection] = the keyboard's "Sel" (shift) mode is on. */
data class KeyCommand(val id: Long, val key: EditorKey, val extendSelection: Boolean)

/** Pure text/selection transforms behind the floating keyboard (no Android dependencies besides Compose text types). */
object EditorKeyEngine {
    private val PAIRS = setOf("()", "[]", "{}", "\"\"", "''")
    private val CLOSERS = setOf(")", "]", "}")

    private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '_'

    private fun lineStart(t: String, i: Int): Int = if (i <= 0) 0 else t.lastIndexOf('\n', i - 1) + 1

    private fun lineEnd(t: String, i: Int): Int {
        val e = t.indexOf('\n', i.coerceIn(0, t.length))
        return if (e < 0) t.length else e
    }

    private fun tv(text: String, sel: TextRange) = TextFieldValue(text, sel)

    private fun tv(text: String, cursor: Int) = TextFieldValue(text, TextRange(cursor.coerceIn(0, text.length)))

    /** Caret moved to [newCursor]; with [extend] the selection anchor stays where it was. */
    private fun moved(v: TextFieldValue, newCursor: Int, extend: Boolean): TextFieldValue {
        val c = newCursor.coerceIn(0, v.text.length)
        return if (extend) tv(v.text, TextRange(v.selection.start, c)) else tv(v.text, c)
    }

    private fun up(t: String, pos: Int, col: Int): Int {
        val ls = lineStart(t, pos)
        if (ls == 0) return 0
        val prevEnd = ls - 1
        val prevStart = lineStart(t, prevEnd)
        return prevStart + minOf(col, prevEnd - prevStart)
    }

    private fun down(t: String, pos: Int, col: Int): Int {
        val le = lineEnd(t, pos)
        if (le >= t.length) return t.length
        val nextStart = le + 1
        val nextEnd = lineEnd(t, nextStart)
        return nextStart + minOf(col, nextEnd - nextStart)
    }

    private fun wordBounds(t: String, cur: Int): Pair<Int, Int>? {
        var s = cur.coerceIn(0, t.length)
        var e = s
        while (s > 0 && isWordChar(t[s - 1])) s--
        while (e < t.length && isWordChar(t[e])) e++
        return if (e > s) s to e else null
    }

    private fun findWord(t: String, w: String, from: Int, forward: Boolean): Int {
        fun ok(i: Int) = (i == 0 || !isWordChar(t[i - 1])) && (i + w.length >= t.length || !isWordChar(t[i + w.length]))
        if (forward) {
            var i = t.indexOf(w, from)
            while (i >= 0 && !ok(i)) i = t.indexOf(w, i + 1)
            if (i < 0) {
                i = t.indexOf(w)
                while (i >= 0 && !ok(i)) i = t.indexOf(w, i + 1)
            }
            return i
        }
        var i = if (from < 0) -1 else t.lastIndexOf(w, from)
        while (i >= 0 && !ok(i)) i = if (i == 0) -1 else t.lastIndexOf(w, i - 1)
        if (i < 0) {
            i = t.lastIndexOf(w)
            while (i >= 0 && !ok(i)) i = if (i == 0) -1 else t.lastIndexOf(w, i - 1)
        }
        return i
    }

    /** Whole lines touched by the selection: [start, endExclusive) — endExclusive is the '\n' index or text length. */
    private fun blockRange(t: String, sel: TextRange): Pair<Int, Int> {
        val a = sel.min
        var b = sel.max
        if (b > a && b > 0 && t[b - 1] == '\n') b -= 1
        return lineStart(t, a) to lineEnd(t, b)
    }

    private fun replace(v: TextFieldValue, text: String, cursorBack: Int): TextFieldValue {
        val t = v.text
        val a = v.selection.min
        val b = v.selection.max
        val newText = t.substring(0, a) + text + t.substring(b)
        return tv(newText, a + text.length - cursorBack)
    }

    private fun transformLines(v: TextFieldValue, f: (List<String>) -> List<String>): TextFieldValue {
        val t = v.text
        val (bs, be) = blockRange(t, v.selection)
        val block = t.substring(bs, be)
        val newBlock = f(block.split('\n')).joinToString("\n")
        val newText = t.substring(0, bs) + newBlock + t.substring(be)
        return if (block.contains('\n') || !v.selection.collapsed) {
            tv(newText, TextRange(bs, bs + newBlock.length))
        } else {
            tv(newText, maxOf(bs, v.selection.end + (newBlock.length - block.length)))
        }
    }

    private fun insert(v: TextFieldValue, k: EditorKey.Insert): TextFieldValue {
        val t = v.text
        val sel = v.selection
        // Typing a closer right before the same closer just steps over it.
        if (sel.collapsed && k.text in CLOSERS && sel.start < t.length && t[sel.start].toString() == k.text) {
            return tv(t, sel.start + 1)
        }
        // Pair key with a selection: wrap the selection.
        if (k.text.length == 2 && k.cursorBack == 1 && !sel.collapsed) {
            val inner = t.substring(sel.min, sel.max)
            return replace(v, k.text.substring(0, 1) + inner + k.text.substring(1), 0)
        }
        return replace(v, k.text, k.cursorBack)
    }

    /** Text for the Copy key: the selection, or the current line when nothing is selected. */
    fun copyText(v: TextFieldValue): String {
        val t = v.text
        if (!v.selection.collapsed) return t.substring(v.selection.min, v.selection.max)
        return t.substring(lineStart(t, v.selection.end), lineEnd(t, v.selection.end)) + "\n"
    }

    /** Cut: removes the selection, or the current line when nothing is selected. */
    fun cut(v: TextFieldValue): TextFieldValue {
        if (!v.selection.collapsed) return replace(v, "", 0)
        return apply(v, EditorKey.Act(KeyAction.DeleteLine), false, 4, 10)
    }

    fun paste(v: TextFieldValue, text: String): TextFieldValue = replace(v, text, 0)

    fun apply(
        v: TextFieldValue,
        key: EditorKey,
        extend: Boolean,
        tabSize: Int,
        pageLines: Int,
    ): TextFieldValue {
        if (key is EditorKey.Insert) return insert(v, key)
        val action = (key as EditorKey.Act).action
        val t = v.text
        val sel = v.selection
        val cur = sel.end.coerceIn(0, t.length)
        val ls = lineStart(t, cur)
        val le = lineEnd(t, cur)
        val col = cur - ls

        return when (action) {
            KeyAction.Left ->
                if (!extend && !sel.collapsed) moved(v, sel.min, false) else moved(v, cur - 1, extend)
            KeyAction.Right ->
                if (!extend && !sel.collapsed) moved(v, sel.max, false) else moved(v, cur + 1, extend)
            KeyAction.Up -> moved(v, up(t, cur, col), extend)
            KeyAction.Down -> moved(v, down(t, cur, col), extend)
            KeyAction.Home -> {
                // Smart home: first press -> first non-blank character, second press -> column 0.
                val first = ls + t.substring(ls, le).takeWhile { it == ' ' || it == '\t' }.length
                moved(v, if (cur == first) ls else first, extend)
            }
            KeyAction.End -> moved(v, le, extend)
            KeyAction.WordLeft -> {
                var i = cur
                while (i > 0 && !isWordChar(t[i - 1])) i--
                while (i > 0 && isWordChar(t[i - 1])) i--
                moved(v, i, extend)
            }
            KeyAction.WordRight -> {
                var i = cur
                while (i < t.length && !isWordChar(t[i])) i++
                while (i < t.length && isWordChar(t[i])) i++
                moved(v, i, extend)
            }
            KeyAction.DocStart -> moved(v, 0, extend)
            KeyAction.DocEnd -> moved(v, t.length, extend)
            KeyAction.PageUp -> {
                var p = cur
                repeat(pageLines.coerceAtLeast(1)) { p = up(t, p, col) }
                moved(v, p, extend)
            }
            KeyAction.PageDown -> {
                var p = cur
                repeat(pageLines.coerceAtLeast(1)) { p = down(t, p, col) }
                moved(v, p, extend)
            }
            KeyAction.BlockUp, KeyAction.BlockDown -> {
                // Jump to the previous / next blank line (paragraph / function boundary).
                val lines = t.split('\n')
                val starts = IntArray(lines.size)
                var acc = 0
                for (i in lines.indices) {
                    starts[i] = acc
                    acc += lines[i].length + 1
                }
                val curLine = t.substring(0, cur).count { it == '\n' }
                if (action == KeyAction.BlockDown) {
                    var idx = curLine
                    while (idx < lines.size && lines[idx].isBlank()) idx++
                    while (idx < lines.size && lines[idx].isNotBlank()) idx++
                    moved(v, if (idx >= lines.size) t.length else starts[idx], extend)
                } else {
                    var idx = curLine - 1
                    while (idx >= 0 && lines[idx].isBlank()) idx--
                    while (idx >= 0 && lines[idx].isNotBlank()) idx--
                    moved(v, if (idx < 0) 0 else starts[idx], extend)
                }
            }
            KeyAction.MatchBracket ->
                CodeEditorEngine.findMatchingBracketIndex(t, cur)?.let { moved(v, it, extend) } ?: v
            KeyAction.NextOccurrence, KeyAction.PrevOccurrence -> {
                val b = wordBounds(t, cur)
                if (b == null) {
                    v
                } else {
                    val w = t.substring(b.first, b.second)
                    val i = if (action == KeyAction.NextOccurrence) {
                        findWord(t, w, b.second, true)
                    } else {
                        findWord(t, w, b.first - 1, false)
                    }
                    if (i < 0) v else moved(v, i, extend)
                }
            }
            KeyAction.Backspace -> when {
                !sel.collapsed -> replace(v, "", 0)
                cur == 0 -> v
                cur < t.length && t.substring(cur - 1, cur + 1) in PAIRS ->
                    tv(t.removeRange(cur - 1, cur + 1), cur - 1)
                else -> tv(t.removeRange(cur - 1, cur), cur - 1)
            }
            KeyAction.DeleteForward -> when {
                !sel.collapsed -> replace(v, "", 0)
                cur >= t.length -> v
                else -> tv(t.removeRange(cur, cur + 1), cur)
            }
            KeyAction.Enter -> replace(v, "\n", 0)
            KeyAction.Tab -> {
                val multiLine = !sel.collapsed && t.substring(sel.min, sel.max).contains('\n')
                if (multiLine) {
                    val pad = " ".repeat(tabSize)
                    transformLines(v) { lines -> lines.map { if (it.isEmpty()) it else pad + it } }
                } else {
                    replace(v, " ".repeat(tabSize), 0)
                }
            }
            KeyAction.Outdent -> transformLines(v) { lines ->
                lines.map { line ->
                    if (line.startsWith("\t")) line.drop(1)
                    else line.drop(minOf(tabSize, line.takeWhile { it == ' ' }.length))
                }
            }
            KeyAction.ToggleComment -> transformLines(v) { lines ->
                val nonBlank = lines.filter { it.isNotBlank() }
                val allCommented = nonBlank.isNotEmpty() && nonBlank.all { it.trimStart().startsWith("//") }
                if (allCommented) {
                    lines.map { line ->
                        val i = line.indexOf("//")
                        if (i < 0 || line.isBlank()) line
                        else line.removeRange(i, i + (if (line.startsWith(" ", i + 2)) 3 else 2))
                    }
                } else {
                    lines.map { line ->
                        if (line.isBlank()) line
                        else {
                            val ind = line.length - line.trimStart().length
                            line.substring(0, ind) + "// " + line.substring(ind)
                        }
                    }
                }
            }
            KeyAction.DeleteLine -> {
                val (bs, be) = blockRange(t, sel)
                when {
                    be < t.length -> tv(t.removeRange(bs, be + 1), bs)
                    bs > 0 -> {
                        val nt = t.removeRange(bs - 1, be)
                        tv(nt, lineStart(nt, bs - 1))
                    }
                    else -> tv("", 0)
                }
            }
            KeyAction.DuplicateLine -> {
                val (bs, be) = blockRange(t, sel)
                val block = t.substring(bs, be)
                val shift = block.length + 1
                tv(
                    t.substring(0, be) + "\n" + block + t.substring(be),
                    TextRange(sel.start + shift, sel.end + shift),
                )
            }
            KeyAction.MoveLineUp -> {
                val (bs, be) = blockRange(t, sel)
                if (bs == 0) {
                    v
                } else {
                    val prevEnd = bs - 1
                    val prevStart = lineStart(t, prevEnd)
                    val prevLine = t.substring(prevStart, prevEnd)
                    val block = t.substring(bs, be)
                    val shift = prevLine.length + 1
                    tv(
                        t.substring(0, prevStart) + block + "\n" + prevLine + t.substring(be),
                        TextRange(sel.start - shift, sel.end - shift),
                    )
                }
            }
            KeyAction.MoveLineDown -> {
                val (bs, be) = blockRange(t, sel)
                if (be >= t.length) {
                    v
                } else {
                    val nextStart = be + 1
                    val nextEnd = lineEnd(t, nextStart)
                    val nextLine = t.substring(nextStart, nextEnd)
                    val block = t.substring(bs, be)
                    val shift = nextLine.length + 1
                    tv(
                        t.substring(0, bs) + nextLine + "\n" + block + t.substring(nextEnd),
                        TextRange(sel.start + shift, sel.end + shift),
                    )
                }
            }
            KeyAction.SelectLine -> {
                val (bs, be) = blockRange(t, sel)
                tv(t, TextRange(bs, minOf(be + 1, t.length)))
            }
            KeyAction.SelectAll -> tv(t, TextRange(0, t.length))
            // Handled by the editor pane (needs clipboard / undo stack):
            KeyAction.Copy, KeyAction.Cut, KeyAction.Paste, KeyAction.Undo, KeyAction.Redo -> v
        }
    }
}
