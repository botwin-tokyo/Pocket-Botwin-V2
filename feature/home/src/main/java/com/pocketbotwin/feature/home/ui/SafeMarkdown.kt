package com.pocketbotwin.feature.home.ui

/** Bounded display-only Markdown. HTML, images, links and tags never execute or fetch. */
sealed interface MarkdownBlock {
    data class Paragraph(val text: String) : MarkdownBlock
    data class Heading(val text: String, val level: Int) : MarkdownBlock
    data class Code(val text: String, val language: String) : MarkdownBlock
    data class Bullet(val text: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
}

object SafeMarkdown {
    const val MAX_TEXT = 128_000
    fun parse(input: String): List<MarkdownBlock> {
        val source = input.take(MAX_TEXT)
        val blocks = mutableListOf<MarkdownBlock>()
        val paragraph = StringBuilder()
        val code = StringBuilder()
        var inCode = false
        var language = ""
        fun flush() {
            if (paragraph.isNotEmpty()) {
                blocks += MarkdownBlock.Paragraph(paragraph.toString().trimEnd())
                paragraph.clear()
            }
        }
        source.lineSequence().forEach { line ->
            if (line.trimStart().startsWith("```")) {
                if (inCode) {
                    blocks += MarkdownBlock.Code(code.toString().trimEnd('\n'), language)
                    code.clear()
                } else {
                    flush()
                    language = line.trim().removePrefix("```").take(40)
                }
                inCode = !inCode
            } else if (inCode) {
                code.append(line).append('\n')
            } else when {
                line.isBlank() -> flush()
                line.matches(Regex("^#{1,6} .+")) -> {
                    flush()
                    blocks += MarkdownBlock.Heading(line.substringAfter(' '), line.takeWhile { it == '#' }.length)
                }
                line.startsWith("- ") || line.startsWith("* ") -> {
                    flush(); blocks += MarkdownBlock.Bullet(line.drop(2))
                }
                line.startsWith("> ") -> {
                    flush(); blocks += MarkdownBlock.Quote(line.drop(2))
                }
                else -> paragraph.append(line).append('\n')
            }
        }
        flush()
        if (inCode) blocks += MarkdownBlock.Code(code.toString().trimEnd('\n'), language)
        if (input.length > MAX_TEXT) blocks += MarkdownBlock.Paragraph("Message display limit reached. Copy or share to view the complete saved message.")
        return blocks
    }
}
