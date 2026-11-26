package com.pocketbotwin.feature.notes

import com.pocketbotwin.feature.notes.domain.*
import org.junit.Assert.*
import org.junit.Test

class NoteValidationTest {
    @Test fun safeMarkdownLeavesHtmlInert() {
        assertEquals(listOf(MarkdownBlock.Paragraph("<script>run()</script>")), parseMarkdown("<script>run()</script>"))
    }
    @Test fun handlesUnclosedCodeFenceWithoutLoss() {
        assertEquals(listOf(MarkdownBlock.Code("one\ntwo")), parseMarkdown("```kotlin\none\ntwo"))
    }
    @Test fun headingAndBulletHaveExplicitSemantics() {
        assertEquals(listOf(MarkdownBlock.Heading("Title", 1), MarkdownBlock.Bullet("item")), parseMarkdown("# Title\n- item"))
    }
    @Test fun boundsLargeNotes() { assertNotNull(NoteValidation.error("Large", "x".repeat(NoteValidation.MAX_BODY_LENGTH + 1))) }
    @Test fun acceptsInternationalTitle() { assertNull(NoteValidation.error("会議", "Notes")) }
}
