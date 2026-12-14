package com.aistudio.atlas.presentation.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class BulletItem(val text: String, val checked: Boolean?, val indent: Int)
    data class BulletList(val items: List<BulletItem>) : MarkdownBlock
    data class OrderedList(val items: List<String>) : MarkdownBlock
    data class Table(val headers: List<String>, val alignments: List<TableAlign>, val rows: List<List<String>>) : MarkdownBlock
    data object HorizontalRule : MarkdownBlock
}

enum class TableAlign { START, CENTER, END }

private val headingRegex = Regex("^(#{1,6})\\s+(.*)$")
private val horizontalRuleRegex = Regex("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$")
private val bulletRegex = Regex("^(\\s*)[-*+]\\s+(\\[(?: |x|X)\\]\\s+)?(.*)$")
private val orderedRegex = Regex("^\\s*\\d+[.)]\\s+(.*)$")
private val tableSeparatorCellRegex = Regex("^:?-{1,}:?$")

fun parseMarkdownBlocks(source: String): List<MarkdownBlock> {
    val lines = source.replace("\r\n", "\n").split("\n")
    val blocks = mutableListOf<MarkdownBlock>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        if (line.isBlank()) {
            i++
            continue
        }
        val trimmed = line.trim()
        if (trimmed.startsWith("```")) {
            val language = trimmed.removePrefix("```").trim()
            val code = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                code += lines[i]
                i++
            }
            if (i < lines.size) i++
            blocks += MarkdownBlock.CodeBlock(language, code.joinToString("\n"))
            continue
        }
        headingRegex.matchEntire(trimmed)?.let { match ->
            blocks += MarkdownBlock.Heading(match.groupValues[1].length, match.groupValues[2].trim())
            i++
            continue
        }
        if (horizontalRuleRegex.matches(line)) {
            blocks += MarkdownBlock.HorizontalRule
            i++
            continue
        }
        if (trimmed.startsWith(">")) {
            val quoted = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                quoted += lines[i].trim().removePrefix(">").removePrefix(" ").trim()
                i++
            }
            blocks += MarkdownBlock.Quote(quoted.joinToString(" ").trim())
            continue
        }
        if (isTableStart(lines, i)) {
            val headers = splitTableRow(line)
            val alignments = splitTableRow(lines[i + 1]).map { cell ->
                val clean = cell.trim()
                when {
                    clean.startsWith(":") && clean.endsWith(":") -> TableAlign.CENTER
                    clean.endsWith(":") -> TableAlign.END
                    else -> TableAlign.START
                }
            }
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].isNotBlank() && lines[i].contains("|")) {
                val cells = splitTableRow(lines[i])
                rows += List(headers.size) { idx -> cells.getOrNull(idx).orEmpty() }
                i++
            }
            blocks += MarkdownBlock.Table(headers, alignments, rows)
            continue
        }
        if (bulletRegex.matches(line)) {
            val items = mutableListOf<MarkdownBlock.BulletItem>()
            while (i < lines.size) {
                val match = bulletRegex.matchEntire(lines[i]) ?: break
                val indent = (match.groupValues[1].length / 2).coerceIn(0, 3)
                val marker = match.groupValues[2]
                val checked = when {
                    marker.isBlank() -> null
                    marker.contains("x", ignoreCase = true) -> true
                    else -> false
                }
                items += MarkdownBlock.BulletItem(match.groupValues[3].trim(), checked, indent)
                i++
            }
            blocks += MarkdownBlock.BulletList(items)
            continue
        }
        if (orderedRegex.matches(line)) {
            val items = mutableListOf<String>()
            while (i < lines.size) {
                val match = orderedRegex.matchEntire(lines[i]) ?: break
                items += match.groupValues[1].trim()
                i++
            }
            blocks += MarkdownBlock.OrderedList(items)
            continue
        }
        // Setext headings: a paragraph line underlined with === or ---
        val next = lines.getOrNull(i + 1)?.trim().orEmpty()
        if (roughlySetextEquals(next)) {
            blocks += MarkdownBlock.Heading(1, trimmed)
            i += 2
            continue
        }
        if (roughlySetextDash(next)) {
            blocks += MarkdownBlock.Heading(2, trimmed)
            i += 2
            continue
        }
        val paragraph = mutableListOf(trimmed)
        i++
        while (i < lines.size && lines[i].isNotBlank() && !isBlockStarter(lines, i)) {
            paragraph += lines[i].trim()
            i++
        }
        blocks += MarkdownBlock.Paragraph(paragraph.joinToString(" ").trim())
    }
    return blocks
}

private fun roughlySetextEquals(line: String): Boolean = line.isNotEmpty() && line.all { it == '=' }
private fun roughlySetextDash(line: String): Boolean = line.length >= 3 && line.all { it == '-' }

private fun isBlockStarter(lines: List<String>, index: Int): Boolean {
    val line = lines[index]
    val trimmed = line.trim()
    return trimmed.startsWith("```") ||
        headingRegex.matches(trimmed) ||
        horizontalRuleRegex.matches(line) ||
        trimmed.startsWith(">") ||
        bulletRegex.matches(line) ||
        orderedRegex.matches(line) ||
        isTableStart(lines, index)
}

private fun isTableStart(lines: List<String>, index: Int): Boolean {
    if (!lines[index].contains("|")) return false
    val separator = lines.getOrNull(index + 1) ?: return false
    if (!separator.contains("|")) return false
    val cells = splitTableRow(separator)
    return cells.isNotEmpty() && cells.all { tableSeparatorCellRegex.matches(it.trim()) }
}

private fun splitTableRow(line: String): List<String> {
    var text = line.trim()
    if (text.startsWith("|")) text = text.removePrefix("|")
    if (text.endsWith("|")) text = text.removeSuffix("|")
    return text.split("|").map { it.trim() }
}

private val inlineLinkRegex = Regex("""<a\s+[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val inlineCodeRegex = Regex("`([^`\\n]+)`")
private val inlineImageRegex = Regex("""!\[([^\]]*)\]\(([^)\s]+)\)""")
private val inlineLinkMdRegex = Regex("""\[([^\]]+)\]\(([^)\s]+)\)""")
private val inlineBoldRegex = Regex("(\\*\\*|__)(.+?)\\1", RegexOption.DOT_MATCHES_ALL)
private val inlineStrikeRegex = Regex("~~([^~\\n]+)~~")
private val inlineItalicRegex = Regex("\\*([^\\*\\n]+)\\*|(?<![A-Za-z0-9_])_([^_\\n]+)_(?![A-Za-z0-9_])")
private val inlineAutolinkRegex = Regex("https?://[^\\s)\\]]+")

fun parseInline(rawText: String, codeBackground: Color, linkColor: Color): AnnotatedString {
    var text = inlineLinkRegex.replace(rawText) { match -> "[" + match.groupValues[2] + "](" + match.groupValues[1] + ")" }
    text = text.replace(Regex("(?i)<br\\s*/?>"), "\n")
    text = text.replace(Regex("(?i)</p>"), "\n\n")
    text = text.replace(Regex("<[^>]+>"), "")
    return buildAnnotatedString { appendInline(text, false, false, false, codeBackground, linkColor) }
}

private enum class InlineKind { CODE, IMAGE, LINK, BOLD, STRIKE, ITALIC, AUTOLINK }

private data class InlineMatch(val start: Int, val end: Int, val kind: InlineKind, val match: MatchResult)

private fun AnnotatedString.Builder.appendInline(
    text: String,
    bold: Boolean,
    italic: Boolean,
    strike: Boolean,
    codeBackground: Color,
    linkColor: Color
) {
    var pos = 0
    while (pos < text.length) {
        val found = findInlineMatch(text, pos)
        if (found == null) {
            appendStyled(text.substring(pos), bold, italic, strike)
            break
        }
        if (found.start > pos) {
            appendStyled(text.substring(pos, found.start), bold, italic, strike)
        }
        val match = found.match
        when (found.kind) {
            InlineKind.CODE -> withStyle(
                SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground)
            ) { append(match.groupValues[1]) }
            InlineKind.IMAGE -> {
                val label = match.groupValues[1].ifBlank { match.groupValues[2] }
                appendLink(url = match.groupValues[2], label = label, bold, italic, strike, linkColor)
            }
            InlineKind.LINK -> appendLink(url = match.groupValues[2], label = match.groupValues[1], bold, italic, strike, linkColor)
            InlineKind.AUTOLINK -> appendLink(url = match.groupValues[0], label = match.groupValues[0], bold, italic, strike, linkColor)
            InlineKind.BOLD -> appendInline(match.groupValues[2], bold = true, italic = italic, strike = strike, codeBackground = codeBackground, linkColor = linkColor)
            InlineKind.STRIKE -> appendInline(match.groupValues[1], bold = bold, italic = italic, strike = true, codeBackground = codeBackground, linkColor = linkColor)
            InlineKind.ITALIC -> {
                val inner = match.groupValues[1].ifEmpty { match.groupValues[2] }
                appendInline(inner, bold = bold, italic = true, strike = strike, codeBackground = codeBackground, linkColor = linkColor)
            }
        }
        pos = found.end
    }
}

private fun AnnotatedString.Builder.appendLink(url: String, label: String, bold: Boolean, italic: Boolean, strike: Boolean, linkColor: Color) {
    pushStringAnnotation("URL", url)
    withStyle(
        SpanStyle(
            color = linkColor,
            fontWeight = if (bold) FontWeight.Bold else null,
            fontStyle = if (italic) FontStyle.Italic else null,
            textDecoration = TextDecoration.Underline
        )
    ) {
        append(label)
    }
    pop()
}

private fun AnnotatedString.Builder.appendStyled(text: String, bold: Boolean, italic: Boolean, strike: Boolean) {
    if (text.isEmpty()) return
    if (!bold && !italic && !strike) {
        append(text)
        return
    }
    withStyle(
        SpanStyle(
            fontWeight = if (bold) FontWeight.Bold else null,
            fontStyle = if (italic) FontStyle.Italic else null,
            textDecoration = if (strike) TextDecoration.LineThrough else null
        )
    ) { append(text) }
}

private fun findInlineMatch(text: String, from: Int): InlineMatch? {
    val candidates = listOf(
        InlineKind.CODE to inlineCodeRegex,
        InlineKind.IMAGE to inlineImageRegex,
        InlineKind.LINK to inlineLinkMdRegex,
        InlineKind.BOLD to inlineBoldRegex,
        InlineKind.STRIKE to inlineStrikeRegex,
        InlineKind.ITALIC to inlineItalicRegex,
        InlineKind.AUTOLINK to inlineAutolinkRegex
    )
    var best: InlineMatch? = null
    for ((kind, regex) in candidates) {
        val match = regex.find(text, from) ?: continue
        val current = best
        if (current == null || match.range.first < current.start) {
            best = InlineMatch(match.range.first, match.range.last + 1, kind, match)
        }
    }
    return best
}
