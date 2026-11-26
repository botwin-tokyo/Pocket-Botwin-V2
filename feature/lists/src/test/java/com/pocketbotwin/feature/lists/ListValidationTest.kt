package com.pocketbotwin.feature.lists

import com.pocketbotwin.feature.lists.domain.ListValidation
import org.junit.Assert.*
import org.junit.Test

class ListValidationTest {
    @Test fun validatesOptionalDueDate() {
        assertNull(ListValidation.dueDateError(""))
        assertNull(ListValidation.dueDateError("2026-09-30"))
        assertNotNull(ListValidation.dueDateError("2026-02-30"))
    }
    @Test fun movePreservesIdentityAndRelativeOrder() {
        assertEquals(listOf("b", "c", "a", "d"), ListValidation.move(listOf("a", "b", "c", "d"), 0, 2))
    }
    @Test(expected = IllegalArgumentException::class) fun staleMoveRejected() { ListValidation.move(listOf("a"), 1, 0) }
    @Test fun blankAndMultilineNamesRejected() {
        assertNotNull(ListValidation.titleError("   "))
        assertNotNull(ListValidation.titleError("One\nTwo"))
    }
    @Test fun owningRepositoryTitlePolicyMatchesUiBoundary() {
        assertNull(ListValidation.titleError("x".repeat(240)))
        assertNull(ListValidation.titleError("  " + "x".repeat(240) + "  "))
        assertNotNull(ListValidation.titleError("x".repeat(241)))
        assertNotNull(ListValidation.itemError("x".repeat(241), "notes"))
    }
    @Test fun itemNotesAreBoundedWithoutRejectingOrdinaryMultilineText() {
        assertNull(ListValidation.itemError("Task", "Line one\nLine two"))
        assertNull(ListValidation.itemError("Task", "x".repeat(100_000)))
        assertNotNull(ListValidation.itemError("Task", "x".repeat(100_001)))
        assertNotNull(ListValidation.itemError("  ", ""))
    }

}
