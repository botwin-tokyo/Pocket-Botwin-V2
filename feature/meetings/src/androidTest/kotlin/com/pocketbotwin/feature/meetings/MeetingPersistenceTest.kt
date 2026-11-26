package com.pocketbotwin.feature.meetings

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.contracts.NoteRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Requires an instrumented Android device; these tests are not JVM qualification evidence. */
@RunWith(AndroidJUnit4::class)
class MeetingPersistenceTest {
    @Test fun revisionConflictPreservesSavedTranscript() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MeetingDatabase::class.java).build()
        try {
            val repository = RoomMeetingRepository(db.meetings())
            val initial = (repository.save(MeetingDraft("meeting", "Planning", "First transcript"), 0) as WriteResult.Saved).value
            val second = (repository.save(initial.copy(transcript = "Reviewed transcript"), initial.revision) as WriteResult.Saved).value
            val stale = repository.save(initial.copy(transcript = "Stale edit"), initial.revision)
            assertTrue(stale is WriteResult.Conflict)
            assertEquals("Reviewed transcript", repository.get("meeting")!!.transcript)
            assertEquals(initial.transcriptRevision + 1, second.transcriptRevision)
        } finally { db.close() }
    }
    @Test fun staleSummaryCannotBeSavedAndSameNoteSaveIsIdempotent() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MeetingDatabase::class.java).build()
        try {
            val repository = RoomMeetingRepository(db.meetings()); val notes = MemoryNotes()
            var meeting = (repository.save(MeetingDraft("meeting", "Planning", "Transcript"), 0) as WriteResult.Saved).value
            assertTrue(repository.saveLinkedNote(meeting.copy(summary = "Old summary", summaryTranscriptRevision = 0), notes) is WriteResult.Rejected)
            meeting = (repository.save(meeting.copy(summary = "Decisions", summaryTranscriptRevision = meeting.transcriptRevision), meeting.revision) as WriteResult.Saved).value
            meeting = (repository.saveLinkedNote(meeting, notes) as WriteResult.Saved).value
            // A successful link checkpoints a new meeting revision, even when the Note already exists.
            meeting = (repository.saveLinkedNote(meeting, notes) as WriteResult.Saved).value
            assertEquals(1, notes.values.value.size)
            assertEquals(1, db.meetings().operations("meeting").size)
            assertEquals("LINKED", db.meetings().operations("meeting").single().stage)
            val edited = notes.values.value.single().copy(body = "Edited independently")
            notes.values.value = listOf(edited)
            val refused = repository.saveLinkedNote(meeting, notes)
            assertTrue(refused is WriteResult.Failed)
            assertEquals("NOTE_EXISTS", (refused as WriteResult.Failed).error.code)
            assertEquals("Edited independently", notes.values.value.single().body)

        } finally { db.close() }
    }
}
private class MemoryNotes : NoteRepository {
    val values = MutableStateFlow<List<Note>>(emptyList())
    override fun observeNotes() = values
    override suspend fun get(id: RecordId) = values.value.firstOrNull { it.id == id }
    override suspend fun save(note: Note, expectedRevision: Long): WriteResult<Note> {
        val current = get(note.id)
        if (current != null && current.revision != expectedRevision) return WriteResult.Conflict(current)
        val saved = note.copy(revision = expectedRevision + 1)
        values.value = values.value.filterNot { it.id == note.id } + saved
        return WriteResult.Saved(saved)
    }
    override suspend fun delete(id: RecordId, expectedRevision: Long) = WriteResult.Saved(Unit)
}
