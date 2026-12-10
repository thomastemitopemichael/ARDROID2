package com.example.ardroid.editor

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import com.example.ardroid.core.nativebridge.CodeFoldRange

/**
 * VS Code style folding. A collapsed region keeps its first line and shows `... }` in place of the
 * hidden lines, so the text field, the caret and the line-number gutter all stay in sync.
 */
object CodeFolding {

    data class Region(val startLine: Int, val endLine: Int)

    /** One fold start per line (the widest region wins), only regions that span more than one line. */
    fun normalize(folds: List<CodeFoldRange>, lineCount: Int): List<Region> =
        folds.asSequence()
            .filter { it.startLine >= 0 && it.endLine > it.startLine && it.startLine < lineCount }
            .map { Region(it.startLine, it.endLine.coerceAtMost(lineCount - 1)) }
            .filter { it.endLine > it.startLine }
            .groupBy { it.startLine }
            .map { (_, rs) -> rs.maxByOrNull { it.endLine }!! }
            .sortedBy { it.startLine }
            .toList()

    /** Collapsed regions that are not hidden inside another collapsed region. */
    fun effectiveCollapsed(regions: List<Region>, collapsedStarts: Set<Int>): List<Region> {
        val out = mutableListOf<Region>()
        var lastEnd = -1
        for (r in regions) {
            if (r.startLine !in collapsedStarts) continue
            if (r.startLine <= lastEnd) continue
            out += r
            lastEnd = r.endLine
        }
        return out
    }

    /** Original line indexes that are still displayed, in order. */
    fun visibleLines(lineCount: Int, collapsed: List<Region>): IntArray {
        val out = IntArray(lineCount)
        var n = 0
        var line = 0
        var ci = 0
        while (line < lineCount) {
            out[n++] = line
            if (ci < collapsed.size && collapsed[ci].startLine == line) {
                line = collapsed[ci].endLine + 1
                ci++
            } else {
                line++
            }
        }
        return out.copyOf(n)
    }

    private class Segment(val origStart: Int, val origEnd: Int, val replacement: String) {
        val origLen get() = origEnd - origStart
    }

    private class FoldMapping(private val segments: List<Segment>) : OffsetMapping {
        override fun originalToTransformed(offset: Int): Int {
            var shift = 0
            for (s in segments) {
                if (offset <= s.origStart) break
                if (offset >= s.origEnd) {
                    shift += s.replacement.length - s.origLen
                } else {
                    return s.origStart + shift + s.replacement.length
                }
            }
            return offset + shift
        }

        override fun transformedToOriginal(offset: Int): Int {
            var shift = 0
            for (s in segments) {
                val tStart = s.origStart + shift
                val tEnd = tStart + s.replacement.length
                if (offset <= tStart) break
                if (offset >= tEnd) {
                    shift += s.replacement.length - s.origLen
                } else {
                    return s.origStart
                }
            }
            return (offset - shift).coerceAtLeast(0)
        }
    }

    fun transform(
        text: String,
        highlighted: AnnotatedString,
        collapsed: List<Region>,
        placeholderColor: Color,
    ): TransformedText {
        if (collapsed.isEmpty() || highlighted.length != text.length) {
            return TransformedText(highlighted, OffsetMapping.Identity)
        }
        val lineStarts = ArrayList<Int>()
        lineStarts.add(0)
        for (i in text.indices) if (text[i] == '\n') lineStarts.add(i + 1)
        fun lineEnd(l: Int): Int = if (l + 1 < lineStarts.size) lineStarts[l + 1] - 1 else text.length

        val segments = collapsed.filter { it.endLine < lineStarts.size }.map { r ->
            val tail = text.substring(lineStarts[r.endLine], lineEnd(r.endLine)).trim()
            Segment(lineEnd(r.startLine), lineEnd(r.endLine), if (tail.isEmpty()) " \u2026 " else " \u2026 $tail")
        }
        val built = buildAnnotatedString {
            var cursor = 0
            for (s in segments) {
                append(highlighted.subSequence(cursor, s.origStart))
                pushStyle(SpanStyle(color = placeholderColor))
                append(s.replacement)
                pop()
                cursor = s.origEnd
            }
            append(highlighted.subSequence(cursor, highlighted.length))
        }
        return TransformedText(built, FoldMapping(segments))
    }
}
