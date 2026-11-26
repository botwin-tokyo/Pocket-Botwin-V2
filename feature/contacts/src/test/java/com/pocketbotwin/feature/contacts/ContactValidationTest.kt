package com.pocketbotwin.feature.contacts

import com.pocketbotwin.feature.contacts.domain.ContactValidation
import org.junit.Assert.*
import org.junit.Test

class ContactValidationTest {
    @Test fun normalizesNumbersForCandidateReview() {
        assertEquals("+442012345678", ContactValidation.normalizePhone("00 44 (20) 1234-5678"))
    }
    @Test fun candidateRequiresSharedContactField() {
        assertTrue(ContactValidation.hasCandidateMatch(listOf("+44 20 1234"), emptyList(), listOf("+44201234"), emptyList()))
        assertFalse(ContactValidation.hasCandidateMatch(emptyList(), emptyList(), emptyList(), emptyList()))
    }
    @Test fun emailComparisonIsCaseInsensitive() {
        assertTrue(ContactValidation.hasCandidateMatch(emptyList(), listOf("Person@Example.COM"), emptyList(), listOf("person@example.com")))
    }
    @Test fun validatesEveryEmail() {
        assertNotNull(ContactValidation.error("A", emptyList(), listOf("good@example.com", "bad"), ""))
    }
    @Test fun splitPreservesMultipleDistinctValues() {
        assertEquals(listOf("one@example.com", "two@example.com"), ContactValidation.splitValues(" one@example.com\n\ntwo@example.com\none@example.com "))
    }
}
