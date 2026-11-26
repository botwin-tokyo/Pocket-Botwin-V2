package com.pocketbotwin.core.model
import org.junit.Assert.*
import org.junit.Test
class LocalDomainSafetyTest {
    @Test fun `provenance field labels and source links are bounded non executable data`() {
        val n=Note(RecordId("n"),"Title",provenance=listOf(Provenance("OCR", "selected-image")))
        assertTrue(RecordValidators.note(n) is ValidationResult.Valid)
        assertTrue(RecordValidators.note(n.copy(provenance=listOf(Provenance("x\ny")))) is ValidationResult.Invalid)
        val source=ContactSourceLink("android-selected-contact","lookup",1)
        val c=Contact(RecordId("c"),"Name",sourceLinks=listOf(source))
        assertTrue(RecordValidators.contact(c) is ValidationResult.Valid)
        assertTrue(RecordValidators.contact(c.copy(sourceLinks=listOf(source,source))) is ValidationResult.Invalid)
        assertTrue(RecordValidators.contact(c.copy(phones=listOf(ContactField("123", "x\ny")))) is ValidationResult.Invalid)
        assertTrue(RecordValidators.contact(c.copy(sourceLinks=listOf(source.copy(lookupKey="")))) is ValidationResult.Invalid)
    }
    @Test fun `domain ports reject oversized notes locations and invalid reminder revisions`() {
        val event=CalendarEvent(RecordId("e"),"Event",EventSchedule.AllDay("2026-10-01","2026-10-02"))
        assertTrue(RecordValidators.event(event.copy(reminderMinutesBefore=-1)) is ValidationResult.Invalid)
        assertTrue(RecordValidators.event(event.copy(location="x".repeat(2001))) is ValidationResult.Invalid)
        assertTrue(RecordValidators.event(event.copy(revision=-1)) is ValidationResult.Invalid)
        val item=ListItem(RecordId("i"),RecordId("l"),"Item",notes="x".repeat(100001))
        assertTrue(RecordValidators.listItem(item) is ValidationResult.Invalid)
    }
}
