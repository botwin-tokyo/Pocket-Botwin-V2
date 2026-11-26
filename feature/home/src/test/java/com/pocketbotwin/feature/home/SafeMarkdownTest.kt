package com.pocketbotwin.feature.home

import com.pocketbotwin.feature.home.ui.MarkdownBlock
import com.pocketbotwin.feature.home.ui.SafeMarkdown
import org.junit.Assert.*
import org.junit.Test

class SafeMarkdownTest {
    @Test fun parsesUnclosedFenceAsDisplayOnlyCode() {
        assertEquals(listOf(MarkdownBlock.Code("rm -rf /", "sh")), SafeMarkdown.parse("```sh\nrm -rf /"))
    }
    @Test fun htmlAndLinksRemainPlainContent() {
        val text = "<script>alert(1)</script> [click](https://example.test)"
        assertEquals(listOf(MarkdownBlock.Paragraph(text)), SafeMarkdown.parse(text))
    }
    @Test fun headingsListsAndParagraphsHaveStableOrder() {
        assertEquals(listOf(MarkdownBlock.Heading("Hello", 1), MarkdownBlock.Bullet("One"), MarkdownBlock.Paragraph("Text")), SafeMarkdown.parse("# Hello\n- One\n\nText"))
    }
    @Test fun boundsUntrustedInput() {
        assertTrue(SafeMarkdown.parse("a".repeat(200_000)).last() is MarkdownBlock.Paragraph)
        assertEquals(SafeMarkdown.MAX_TEXT, (SafeMarkdown.parse("a".repeat(200_000)).first() as MarkdownBlock.Paragraph).text.length)
    }
}
