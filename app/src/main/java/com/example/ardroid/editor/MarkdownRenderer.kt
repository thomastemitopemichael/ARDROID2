package com.example.ardroid.editor

import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.footnotes.FootnotesExtension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.heading.anchor.HeadingAnchorExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer

/** GitHub Flavored Markdown -> a complete HTML page styled like a README on github.com. */
object MarkdownRenderer {
    private val extensions = listOf(
        AutolinkExtension.create(),
        FootnotesExtension.create(),
        StrikethroughExtension.create(),
        TablesExtension.create(),
        HeadingAnchorExtension.create(),
        TaskListItemsExtension.create(),
    )
    private val parser = Parser.builder().extensions(extensions).build()
    private val renderer = HtmlRenderer.builder().extensions(extensions).build()

    private val alert = Regex("""<blockquote>\s*<p>\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\s*""", RegexOption.IGNORE_CASE)

    fun toHtml(markdown: String, dark: Boolean): String {
        val body = alert.replace(renderer.render(parser.parse(markdown))) {
            val kind = it.groupValues[1].lowercase()
            "<blockquote class=\"alert $kind\"><p class=\"title\">${kind.replaceFirstChar(Char::uppercase)}</p><p>"
        }
        val colors = if (dark) {
            "--fg:#e6edf3;--bg:#0d1117;--muted:#8d96a0;--border:#30363d;--code:#161b22;--link:#4493f8"
        } else {
            "--fg:#1f2328;--bg:#ffffff;--muted:#59636e;--border:#d1d9e0;--code:#f6f8fa;--link:#0969da"
        }
        return """<!DOCTYPE html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>:root{$colors}$CSS</style></head><body>$body</body></html>"""
    }

    private const val CSS = """
body{margin:0;padding:16px;background:var(--bg);color:var(--fg);font:16px/1.5 -apple-system,Segoe UI,Roboto,sans-serif;overflow-wrap:break-word}
a{color:var(--link);text-decoration:none}
h1,h2,h3,h4,h5,h6{margin:24px 0 16px;font-weight:600;line-height:1.25}
h1{font-size:2em}h2{font-size:1.5em}h1,h2{padding-bottom:.3em;border-bottom:1px solid var(--border)}
h3{font-size:1.25em}h6{color:var(--muted)}
body>:first-child{margin-top:0}
p,ul,ol,pre,table,blockquote{margin:0 0 16px}
ul,ol{padding-left:2em}li+li{margin-top:.25em}
input[type=checkbox]{margin:0 .4em 0 0}
code{font:85% ui-monospace,monospace;background:var(--code);padding:.2em .4em;border-radius:6px}
pre{background:var(--code);padding:16px;border-radius:6px;overflow:auto;line-height:1.45}
pre code{background:none;padding:0;white-space:pre;overflow-wrap:normal}
table{display:block;width:max-content;max-width:100%;overflow:auto;border-collapse:collapse}
th,td{border:1px solid var(--border);padding:6px 13px}tr:nth-child(2n){background:var(--code)}
img{max-width:100%}
hr{height:4px;border:0;background:var(--border);margin:24px 0}
blockquote{margin-left:0;padding:0 1em;color:var(--muted);border-left:4px solid var(--border)}
blockquote.alert{color:var(--fg)}
.alert .title{font-weight:600;margin-bottom:4px}
.note{border-color:#4493f8!important}.note .title{color:#4493f8}
.tip{border-color:#3fb950!important}.tip .title{color:#3fb950}
.important{border-color:#ab7df8!important}.important .title{color:#ab7df8}
.warning{border-color:#d29922!important}.warning .title{color:#d29922}
.caution{border-color:#f85149!important}.caution .title{color:#f85149}
"""
}
