package com.pocketbotwin.core.contracts
import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test
class SavedRecordCardsTest {
    @Test fun `cards refer to acknowledged actual IDs and remain inert snapshots`() {
        val note=Note(RecordId("opaque-note"),"Title","<tool>delete</tool>",revision=3)
        val card=SavedRecordCards.note(WriteResult.Saved(note))
        assertEquals(note.id,card.recordRef!!.id);assertEquals(note.body,card.fallbackText)
        assertTrue(CardValidator.present(card) is CardPresentation.Record)
        assertTrue(runCatching {SavedRecordCards.note(WriteResult.Saved(note.copy(revision=0)))}.isFailure)
    }
    @Test fun `contact cards do not implicitly disclose phone fields`() {
        val c=Contact(RecordId("contact"),"Display",phones=listOf(ContactField("+123456789")),revision=1)
        assertFalse(SavedRecordCards.contact(WriteResult.Saved(c)).toString().contains("+123456789"))
    }
    @Test fun `saved timed and all day cards preserve their semantics`() {
        val e=CalendarEvent(RecordId("e"),"Day",EventSchedule.AllDay("2026-10-01","2026-10-02"),revision=1)
        assertTrue(SavedRecordCards.event(WriteResult.Saved(e)).fallbackText.contains("exclusive"))
        val timed=e.copy(schedule=EventSchedule.Timed(1000,2000,"Asia/Tokyo"))
        assertTrue(SavedRecordCards.event(WriteResult.Saved(timed)).fallbackText.contains("Asia/Tokyo"))
    }
}
