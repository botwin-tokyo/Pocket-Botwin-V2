package com.pocketbotwin.feature.calendar

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.calendar.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CalendarPersistenceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "test_calendar_${java.util.UUID.randomUUID()}.db"
    private var database: CalendarDatabase? = null
    private fun open(): RoomCalendarRepository {
        val db = Room.databaseBuilder(context, CalendarDatabase::class.java, name).build()
        database = db
        return RoomCalendarRepository(db)
    }
    @After fun clean() { database?.close(); context.deleteDatabase(name) }
    @Test fun acknowledgedWriteSurvivesDatabaseReopen() = runBlocking {
        val input = CalendarEvent(RecordId("event-a"), "Dentist", EventSchedule.Timed(1000, 2000, "UTC"))
        val first = open()
        val saved = (first.save(input, 0) as WriteResult.Saved).value
        assertEquals(1L, saved.revision)
        database!!.close()
        val second = open()
        assertEquals(saved, second.get(input.id))
        assertEquals(saved, second.observeEvents().first().single())
    }
    @Test fun staleRevisionCannotOverwriteOrDelete() = runBlocking {
        val repository = open()
        val input = CalendarEvent(RecordId("event-a"), "Dentist", EventSchedule.Timed(1000, 2000, "UTC"))
        val saved = (repository.save(input, 0) as WriteResult.Saved).value
        val changed = saved.copy(title = "Newer version")
        assertTrue(repository.save(changed, saved.revision) is WriteResult.Saved)
        assertTrue(repository.save(saved, saved.revision) is WriteResult.Conflict)
        assertTrue(repository.delete(saved.id, saved.revision) is WriteResult.Rejected)
        assertEquals("Newer version", repository.get(saved.id)?.title)
    }
    @Test fun deletionClearsContentAndCannotResurrectOldId() = runBlocking {
        val repository = open()
        val saved = (repository.save(CalendarEvent(RecordId("event-a"), "Dentist", EventSchedule.Timed(1000, 2000, "UTC")), 0) as WriteResult.Saved).value
        assertTrue(repository.delete(saved.id, saved.revision) is WriteResult.Saved)
        assertNull(repository.get(saved.id))
        assertTrue(repository.observeEvents().first().isEmpty())
        assertEquals(WriteResult.Missing, repository.save(saved.copy(revision = 0), 0))
        val tombstone = database!!.records().get(saved.id.value)!!
        assertTrue(tombstone.deleted)
        assertEquals("", tombstone.payload)
        
    }
    @Test fun closedStoreReturnsScopedFailureWithoutReset() = runBlocking {
        val repository = open()
        repository.observeEvents().first()
        database!!.close()
        assertTrue(repository.save(CalendarEvent(RecordId("event-a"), "Dentist", EventSchedule.Timed(1000, 2000, "UTC")), 0) is WriteResult.Failed)
    }
}
