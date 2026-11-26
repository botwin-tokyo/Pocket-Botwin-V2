package com.pocketbotwin.feature.lists

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.lists.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListsPersistenceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "test_lists_${java.util.UUID.randomUUID()}.db"
    private var database: ListsDatabase? = null
    private fun open(): RoomListsRepository { val db = Room.databaseBuilder(context, ListsDatabase::class.java, name).build(); database = db; return RoomListsRepository(db) }
    @After fun clean() { database?.close(); context.deleteDatabase(name) }
    @Test fun checklistAndCompletionSurviveReopen() = runBlocking {
        val repo = open()
        val list = (repo.saveList(TaskList(RecordId("list-a"), "Errands"), 0) as WriteResult.Saved).value
        val item = (repo.saveItem(ListItem(RecordId("item-a"), list.id, "Milk"), 0) as WriteResult.Saved).value
        val completed = (repo.saveItem(item.copy(completed = true), item.revision) as WriteResult.Saved).value
        val latestList = repo.getList(list.id)
        database!!.close()
        val restarted = open()
        assertEquals(latestList, restarted.getList(list.id))
        assertEquals(completed, restarted.observeItems(list.id).first().single())
    }
    @Test fun reorderingIsAtomicAndChecksWholeRevisionSet() = runBlocking {
        val repo = open()
        val list = (repo.saveList(TaskList(RecordId("list-a"), "Order"), 0) as WriteResult.Saved).value
        val first = (repo.saveItem(ListItem(RecordId("one"), list.id, "One"), 0) as WriteResult.Saved).value
        val second = (repo.saveItem(ListItem(RecordId("two"), list.id, "Two"), 0) as WriteResult.Saved).value
        assertTrue(repo.reorder(list.id, listOf(second.id, first.id), mapOf(first.id to 0L, second.id to second.revision)) is WriteResult.Conflict)
        assertEquals(listOf(first.id, second.id), repo.observeItems(list.id).first().map { it.id })
        assertTrue(repo.reorder(list.id, listOf(second.id, first.id), mapOf(first.id to first.revision, second.id to second.revision)) is WriteResult.Saved)
        assertEquals(listOf(second.id, first.id), repo.observeItems(list.id).first().map { it.id })
    }
    @Test fun missingOrDuplicateIdsCannotCorruptOrder() = runBlocking {
        val repo = open()
        val list = (repo.saveList(TaskList(RecordId("list-a"), "Order"), 0) as WriteResult.Saved).value
        val item = (repo.saveItem(ListItem(RecordId("one"), list.id, "One"), 0) as WriteResult.Saved).value
        assertTrue(repo.reorder(list.id, listOf(item.id, item.id), mapOf(item.id to item.revision)) is WriteResult.Rejected)
        assertEquals(listOf(item.id), repo.observeItems(list.id).first().map { it.id })
    }
    @Test fun listDeletionRemovesItemsInOneTransaction() = runBlocking {
        val repo = open()
        val list = (repo.saveList(TaskList(RecordId("list-a"), "Errands"), 0) as WriteResult.Saved).value
        val item = (repo.saveItem(ListItem(RecordId("one"), list.id, "One"), 0) as WriteResult.Saved).value
        assertTrue(repo.deleteList(list.id, list.revision) is WriteResult.Rejected)
        assertTrue(repo.deleteList(list.id, repo.getList(list.id)!!.revision) is WriteResult.Saved)
        assertTrue(repo.observeItems(list.id).first().isEmpty())
        assertNull(repo.getList(list.id))
        assertEquals("", database!!.records().getItem(item.id.value)!!.payload)
        assertEquals(WriteResult.Missing, repo.saveItem(item, item.revision))
    }
}
