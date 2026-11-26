package com.pocketbotwin.feature.notes

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.notes.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotesPersistenceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "test_notes_${java.util.UUID.randomUUID()}.db"
    private var database: NotesDatabase? = null
    private fun open(): RoomNotesRepository {
        val db = Room.databaseBuilder(context, NotesDatabase::class.java, name).build()
        database = db
        return RoomNotesRepository(db)
    }
    @After fun clean() { database?.close(); context.deleteDatabase(name) }
    @Test fun acknowledgedWriteSurvivesDatabaseReopen() = runBlocking {
        val input = Note(RecordId("note-a"), "Draft", body = "Written offline")
        val first = open()
        val saved = (first.save(input, 0) as WriteResult.Saved).value
        assertEquals(1L, saved.revision)
        database!!.close()
        val second = open()
        assertEquals(saved, second.get(input.id))
        assertEquals(saved, second.observeNotes().first().single())
    }
    @Test fun staleRevisionCannotOverwriteOrDelete() = runBlocking {
        val repository = open()
        val input = Note(RecordId("note-a"), "Draft", body = "Written offline")
        val saved = (repository.save(input, 0) as WriteResult.Saved).value
        val changed = saved.copy(title = "Newer version")
        assertTrue(repository.save(changed, saved.revision) is WriteResult.Saved)
        assertTrue(repository.save(saved, saved.revision) is WriteResult.Conflict)
        assertTrue(repository.delete(saved.id, saved.revision) is WriteResult.Rejected)
        assertEquals("Newer version", repository.get(saved.id)?.title)
    }
    @Test fun deletionClearsContentAndCannotResurrectOldId() = runBlocking {
        val repository = open()
        val saved = (repository.save(Note(RecordId("note-a"), "Draft", body = "Written offline"), 0) as WriteResult.Saved).value
        assertTrue(repository.delete(saved.id, saved.revision) is WriteResult.Saved)
        assertNull(repository.get(saved.id))
        assertTrue(repository.observeNotes().first().isEmpty())
        assertEquals(WriteResult.Missing, repository.save(saved.copy(revision = 0), 0))
        val tombstone = database!!.records().get(saved.id.value)!!
        assertTrue(tombstone.deleted)
        assertEquals("", tombstone.payload)
        assertTrue(database!!.records().revisions(saved.id.value).isEmpty())
    }
    @Test fun closedStoreReturnsScopedFailureWithoutReset() = runBlocking {
        val repository = open()
        repository.observeNotes().first()
        database!!.close()
        assertTrue(repository.save(Note(RecordId("note-a"), "Draft", body = "Written offline"), 0) is WriteResult.Failed)
    }
}
