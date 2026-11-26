package com.pocketbotwin.feature.notes.domain

object NoteValidation {
    const val MAX_BODY_LENGTH = 1_000_000
    fun error(title: String, body: String): String? = when {
        title.isBlank() -> "Add a note title."
        title.trim().length > 240 -> "Keep the title within 240 characters."
        title.any(Char::isISOControl) -> "The title cannot contain line breaks or control characters."
        body.length > MAX_BODY_LENGTH -> "Keep this note within 1,000,000 characters. Split it into smaller notes."
        else -> null
    }
}

/** Deliberately small safe Markdown subset. HTML and links stay inert text. */
sealed interface MarkdownBlock {
    data class Heading(val text: String, val level: Int) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class Bullet(val text: String) : MarkdownBlock
    data class Code(val text: String) : MarkdownBlock
}

fun parseMarkdown(body: String): List<MarkdownBlock> = buildList {
    var fenced = false
    val code = StringBuilder()
    for (line in body.lines()) {
        if (line.startsWith("```")) {
            if (fenced) { add(MarkdownBlock.Code(code.toString().trimEnd())); code.clear() }
            fenced = !fenced
        } else if (fenced) {
            code.append(line).append('\n')
        } else {
            val heading = Regex("^(#{1,6}) (.*)$").matchEntire(line)
            when {
                heading != null -> add(MarkdownBlock.Heading(heading.groupValues[2], heading.groupValues[1].length))
                line.startsWith("- ") || line.startsWith("* ") -> add(MarkdownBlock.Bullet(line.drop(2)))
                line.isNotBlank() -> add(MarkdownBlock.Paragraph(line))
            }
        }
    }
    if (fenced) add(MarkdownBlock.Code(code.toString().trimEnd()))
}
