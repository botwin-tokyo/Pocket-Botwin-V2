package com.pocketbotwin.feature.home

import com.pocketbotwin.feature.home.ui.DraftEditor
import org.junit.Assert.*
import org.junit.Test

class DraftEditorTest {
    @Test fun lateSaveAcknowledgementCannotClearNewerEdits() {
        val editor = DraftEditor().edit("first").edit("second").acknowledge(1)
        assertEquals("second", editor.text)
        assertTrue(editor.dirty)
    }
    @Test fun failedSaveRetainsRecoveryText() {
        val editor = DraftEditor().edit("Keep my writing").fail("Storage full")
        assertEquals("Keep my writing", editor.text)
        assertEquals("Storage full", editor.failure)
        assertTrue(editor.dirty)
    }
    @Test fun acknowledgeExactRevisionMarksSaved() {
        val editor = DraftEditor().edit("persisted").acknowledge(1)
        assertFalse(editor.dirty)
    }
}
