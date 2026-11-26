package com.pocketbotwin.feature.contacts

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.contacts.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContactsPersistenceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "test_contacts_${java.util.UUID.randomUUID()}.db"
    private var database: ContactsDatabase? = null
    private fun open(): RoomContactsRepository {
        val db = Room.databaseBuilder(context, ContactsDatabase::class.java, name).build()
        database = db
        return RoomContactsRepository(db)
    }
    @After fun clean() { database?.close(); context.deleteDatabase(name) }
    @Test fun acknowledgedWriteSurvivesDatabaseReopen() = runBlocking {
        val input = Contact(RecordId("contact-a"), "A person", phones = listOf(ContactField("+44 1234567")), emails = listOf(ContactField("person@example.com")))
        val first = open()
        val saved = (first.save(input, 0) as WriteResult.Saved).value
        assertEquals(1L, saved.revision)
        database!!.close()
        val second = open()
        assertEquals(saved, second.get(input.id))
        assertEquals(saved, second.observeContacts().first().single())
    }
    @Test fun staleRevisionCannotOverwriteOrDelete() = runBlocking {
        val repository = open()
        val input = Contact(RecordId("contact-a"), "A person", phones = listOf(ContactField("+44 1234567")), emails = listOf(ContactField("person@example.com")))
        val saved = (repository.save(input, 0) as WriteResult.Saved).value
        val changed = saved.copy(displayName = "Newer version")
        assertTrue(repository.save(changed, saved.revision) is WriteResult.Saved)
        assertTrue(repository.save(saved, saved.revision) is WriteResult.Conflict)
        assertTrue(repository.delete(saved.id, saved.revision) is WriteResult.Rejected)
        assertEquals("Newer version", repository.get(saved.id)?.displayName)
    }
    @Test fun deletionClearsContentAndCannotResurrectOldId() = runBlocking {
        val repository = open()
        val saved = (repository.save(Contact(RecordId("contact-a"), "A person", phones = listOf(ContactField("+44 1234567")), emails = listOf(ContactField("person@example.com"))), 0) as WriteResult.Saved).value
        assertTrue(repository.delete(saved.id, saved.revision) is WriteResult.Saved)
        assertNull(repository.get(saved.id))
        assertTrue(repository.observeContacts().first().isEmpty())
        assertEquals(WriteResult.Missing, repository.save(saved.copy(revision = 0), 0))
        val tombstone = database!!.records().get(saved.id.value)!!
        assertTrue(tombstone.deleted)
        assertEquals("", tombstone.payload)
        
    }
    @Test fun closedStoreReturnsScopedFailureWithoutReset() = runBlocking {
        val repository = open()
        repository.observeContacts().first()
        database!!.close()
        assertTrue(repository.save(Contact(RecordId("contact-a"), "A person", phones = listOf(ContactField("+44 1234567")), emails = listOf(ContactField("person@example.com"))), 0) is WriteResult.Failed)
    }
    @Test fun selectedImportMergeCanBeUndoneAfterReopen() = runBlocking {
        val repository = open()
        val original = (repository.save(Contact(RecordId("merge-a"), "Existing", phones = listOf(ContactField("+44 1234567"))), 0) as WriteResult.Saved).value
        val imported = original.copy(emails = listOf(ContactField("new@example.com")), sourceLinks = listOf(ContactSourceLink("device", "selected-lookup", 1000)))
        val merged = (repository.saveReviewedImport(imported, original.revision) as WriteResult.Saved).value
        database!!.close()
        val restarted = open()
        assertEquals(original, restarted.previousImport(original.id))
        val restored = (restarted.restorePreviousImport(merged.id, merged.revision) as WriteResult.Saved).value
        assertEquals(original.phones, restored.phones)
        assertTrue(restored.emails.isEmpty())
        assertTrue(restored.sourceLinks.isEmpty())
        assertNull(restarted.previousImport(original.id))
    }
    @Test fun undoImportCannotOverwriteLaterManualEdits() = runBlocking {
        val repository = open()
        val original = (repository.save(Contact(RecordId("merge-a"), "Existing"), 0) as WriteResult.Saved).value
        val merged = (repository.saveReviewedImport(original.copy(emails = listOf(ContactField("new@example.com"))), original.revision) as WriteResult.Saved).value
        val edited = (repository.save(merged.copy(notes = "Keep these later notes"), merged.revision) as WriteResult.Saved).value
        assertTrue(repository.restorePreviousImport(edited.id, edited.revision) is WriteResult.Rejected)
        assertEquals("Keep these later notes", repository.get(edited.id)?.notes)
    }

}
