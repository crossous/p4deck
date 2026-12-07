package dev.p4deck.review

/**
 * The Markdown subset used in review bodies, as Swing HTML: paragraphs, `-`/`*`/`1.` lists,
 * fenced code, inline code, **bold**, *italic* and http(s) links. Everything else is escaped.
 */
object ReviewMarkdown {
    fun escape(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '&' -> append("&amp;")
            '"' -> append("&quot;")
            else -> append(c)
        }
    }

    fun toHtml(markdown: String?): String {
        if (markdown.isNullOrBlank()) return ""
        val out = StringBuilder()
        val paragraph = mutableListOf<String>()
        var list: String? = null
        var code: StringBuilder? = null

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) out.append("<p>").append(inline(paragraph.joinToString(" "))).append("</p>")
            paragraph.clear()
        }
        fun closeList() {
            list?.let { out.append("</$it>") }
            list = null
        }

        for (raw in markdown.replace("\r\n", "\n").split('\n')) {
            val line = raw.trimEnd()
            if (code != null) {
                if (line.trimStart().startsWith("```")) {
                    out.append("<pre>").append(escape(code.toString().trimEnd('\n'))).append("</pre>")
                    code = null
                } else code.append(raw).append('\n')
                continue
            }
            val trimmed = line.trimStart()
            val bullet = Regex("^[-*]\\s+(.*)").find(trimmed)
            val numbered = Regex("^\\d+[.)]\\s+(.*)").find(trimmed)
            when {
                trimmed.startsWith("```") -> { flushParagraph(); closeList(); code = StringBuilder() }
                trimmed.isEmpty() -> { flushParagraph(); closeList() }
                bullet != null || numbered != null -> {
                    flushParagraph()
                    val tag = if (bullet != null) "ul" else "ol"
                    if (list != tag) { closeList(); out.append("<$tag>"); list = tag }
                    out.append("<li>").append(inline((bullet ?: numbered)!!.groupValues[1])).append("</li>")
                }
                trimmed.startsWith("#") -> {
                    flushParagraph(); closeList()
                    out.append("<p><b>").append(inline(trimmed.trimStart('#').trim())).append("</b></p>")
                }
                else -> { closeList(); paragraph += trimmed }
            }
        }
        code?.let { out.append("<pre>").append(escape(it.toString().trimEnd('\n'))).append("</pre>") }
        flushParagraph()
        closeList()
        return out.toString()
    }

    private val CODE = Regex("`([^`]+)`")
    private val BOLD = Regex("\\*\\*(.+?)\\*\\*")
    private val ITALIC = Regex("(?<![*\\w])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![*\\w])")
    private val LINK = Regex("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)")

    private fun inline(text: String): String {
        // Code spans first, so their content is not formatted.
        val parts = mutableListOf<String>()
        var last = 0
        for (m in CODE.findAll(text)) {
            parts += formatted(text.substring(last, m.range.first))
            parts += "<code>" + escape(m.groupValues[1]) + "</code>"
            last = m.range.last + 1
        }
        parts += formatted(text.substring(last))
        return parts.joinToString("")
    }

    private fun formatted(text: String): String {
        var s = escape(text)
        s = LINK.replace(s) { "<a href=\"${it.groupValues[2]}\">${it.groupValues[1]}</a>" }
        s = BOLD.replace(s) { "<b>${it.groupValues[1]}</b>" }
        s = ITALIC.replace(s) { "<i>${it.groupValues[1]}</i>" }
        return s
    }
}
