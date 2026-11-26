package com.pocketbotwin.feature.lists.data

import android.content.Context
import androidx.room.*
import com.pocketbotwin.core.contracts.Clock
import com.pocketbotwin.core.contracts.ListsRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Entity(tableName = "task_lists", indices = [Index("archived")])
data class TaskListEntity(@PrimaryKey val id: String, val title: String, val payload: String, val revision: Long, val createdAtEpochMillis: Long, val updatedAtEpochMillis: Long, val archived: Boolean = false, val deleted: Boolean = false)
@Entity(tableName = "list_items", indices = [Index("listId"), Index(value = ["listId", "position"])])
data class ListItemEntity(@PrimaryKey val id: String, val listId: String, val payload: String, val revision: Long, val position: Long, val createdAtEpochMillis: Long, val updatedAtEpochMillis: Long, val deleted: Boolean = false)
@Dao
interface ListsDao {
    @Query("SELECT * FROM task_lists WHERE deleted = 0 ORDER BY updatedAtEpochMillis DESC") fun observeLists(): Flow<List<TaskListEntity>>
    @Query("SELECT * FROM task_lists WHERE id = :id LIMIT 1") suspend fun getList(id: String): TaskListEntity?
    @Query("SELECT * FROM list_items WHERE listId = :id AND deleted = 0 ORDER BY position, id") fun observeItems(id: String): Flow<List<ListItemEntity>>
    @Query("SELECT * FROM list_items WHERE listId = :id AND deleted = 0 ORDER BY position, id") suspend fun items(id: String): List<ListItemEntity>
    @Query("SELECT * FROM list_items WHERE id = :id LIMIT 1") suspend fun getItem(id: String): ListItemEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putList(value: TaskListEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putItem(value: ListItemEntity)
}
/** First released schema. No destructive fallback is permitted. */
@Database(entities = [TaskListEntity::class, ListItemEntity::class, ListsJournalEntity::class, ListsInboxEntity::class, ListsConflictEntity::class, ListsJournalControl::class], version = 2, exportSchema = true)
abstract class ListsDatabase : RoomDatabase() {
    abstract fun journal(): ListsJournalDao
    abstract fun records(): ListsDao
    companion object {
        fun open(context: Context, demo: Boolean = false): ListsDatabase = Room.databaseBuilder(context.applicationContext, ListsDatabase::class.java, if (demo) "demo_lists_v1.db" else "local_lists_v1.db").addMigrations(ListsJournalSchema.migration).addCallback(ListsJournalSchema.callback).build()
    }
}

class RoomListsRepository(
    private val database: ListsDatabase,
    private val clock: Clock = object : Clock { override fun nowEpochMillis() = System.currentTimeMillis() },
) : ListsRepository {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val replication: com.pocketbotwin.core.contracts.ReplicatedFeatureStore by lazy { ListsReplicationStore(database, this) }
    override fun observeLists(): Flow<List<TaskList>> = database.records().observeLists().map { rows -> rows.map(::decodeList) }
    override fun observeItems(listId: RecordId): Flow<List<ListItem>> = database.records().observeItems(listId.value).map { rows -> rows.map(::decodeItem) }
    override suspend fun getList(id: RecordId): TaskList? = database.records().getList(id.value)?.takeUnless { it.deleted }?.let(::decodeList)

    override suspend fun saveList(list: TaskList, expectedRevision: Long): WriteResult<TaskList> = safely("save_list") {
        com.pocketbotwin.feature.lists.domain.ListValidation.titleError(list.title)?.let { return@safely rejected("title", "INVALID", it) }
        val validation = RecordValidators.title(list.title)
        if (validation is ValidationResult.Invalid) return@safely WriteResult.Rejected(validation.issues)
        database.withTransaction {
            val dao = database.records()
            val old = dao.getList(list.id.value)
            when {
                old?.deleted == true -> WriteResult.Missing
                old == null && expectedRevision != 0L -> WriteResult.Missing
                old != null && old.revision != expectedRevision -> WriteResult.Conflict(decodeList(old))
                else -> {
                    val now = clock.nowEpochMillis()
                    val saved = list.copy(title = list.title.trim(), revision = (old?.revision ?: 0) + 1, createdAtEpochMillis = old?.createdAtEpochMillis ?: now, updatedAtEpochMillis = now)
                    dao.putList(encodeList(saved)); WriteResult.Saved(saved)
                }
            }
        }
    }
    override suspend fun saveItem(item: ListItem, expectedRevision: Long): WriteResult<ListItem> = safely("save_item") {
        com.pocketbotwin.feature.lists.domain.ListValidation.itemError(item.title, item.notes)?.let { return@safely rejected("item", "INVALID", it) }
        val validation = RecordValidators.listItem(item)
        if (validation is ValidationResult.Invalid) return@safely WriteResult.Rejected(validation.issues)
        database.withTransaction {
            val dao = database.records()
            val parent = dao.getList(item.listId.value)
            val old = dao.getItem(item.id.value)
            when {
                parent == null || parent.deleted || old?.deleted == true -> WriteResult.Missing
                parent.archived -> rejected("list", "ARCHIVED", "Restore the list before editing its items.")
                old == null && expectedRevision != 0L -> WriteResult.Missing
                old != null && old.listId != item.listId.value -> rejected("listId", "IMMUTABLE_PARENT", "An item cannot be moved to a different list.")
                old != null && old.revision != expectedRevision -> WriteResult.Conflict(decodeItem(old))
                else -> {
                    val now = clock.nowEpochMillis()
                    val position = if (old == null) (dao.items(item.listId.value).maxOfOrNull { it.position } ?: -1) + 1 else old.position
                    val saved = item.copy(title = item.title.trim(), position = position, revision = (old?.revision ?: 0) + 1, createdAtEpochMillis = old?.createdAtEpochMillis ?: now, updatedAtEpochMillis = now)
                    dao.putItem(encodeItem(saved)); touchList(dao, parent, now); WriteResult.Saved(saved)
                }
            }
        }
    }
    override suspend fun deleteList(id: RecordId, expectedRevision: Long): WriteResult<Unit> = safely("delete_list") {
        database.withTransaction {
            val dao = database.records()
            val old = dao.getList(id.value)
            when {
                old == null || old.deleted -> WriteResult.Missing
                old.revision != expectedRevision -> rejected("revision", "STALE_REVISION", "The list changed. Review it before deleting.")
                else -> {
                    val now = clock.nowEpochMillis()
                    dao.putList(old.copy(title = "", payload = "", deleted = true, revision = old.revision + 1, updatedAtEpochMillis = now))
                    dao.items(id.value).forEach { dao.putItem(it.copy(payload = "", deleted = true, revision = it.revision + 1, updatedAtEpochMillis = now)) }
                    WriteResult.Saved(Unit)
                }
            }
        }
    }
    override suspend fun deleteItem(id: RecordId, expectedRevision: Long): WriteResult<Unit> = safely("delete_item") {
        database.withTransaction {
            val dao = database.records()
            val old = dao.getItem(id.value)
            val parent = old?.let { dao.getList(it.listId) }
            when {
                old == null || old.deleted || parent == null || parent.deleted -> WriteResult.Missing
                parent.archived -> rejected("list", "ARCHIVED", "Restore the list before editing its items.")
                old.revision != expectedRevision -> rejected("revision", "STALE_REVISION", "The item changed. Review it before deleting.")
                else -> { val now = clock.nowEpochMillis(); dao.putItem(old.copy(payload = "", deleted = true, revision = old.revision + 1, updatedAtEpochMillis = now)); touchList(dao, parent, now); WriteResult.Saved(Unit) }
            }
        }
    }
    override suspend fun reorder(listId: RecordId, orderedIds: List<RecordId>, expectedRevisions: Map<RecordId, Long>): WriteResult<List<ListItem>> = safely("reorder") {
        database.withTransaction {
            val dao = database.records()
            val parent = dao.getList(listId.value)
            if (parent == null || parent.deleted) return@withTransaction WriteResult.Missing
            if (parent.archived) return@withTransaction rejected("list", "ARCHIVED", "Restore the list before reordering.")
            val rows = dao.items(listId.value)
            val current = rows.map(::decodeItem)
            if (orderedIds.size != orderedIds.distinct().size || orderedIds.toSet() != current.map { it.id }.toSet())
                return@withTransaction rejected("order", "INVALID_ORDER", "The order must contain every current item exactly once.")
            if (expectedRevisions.keys != current.map { it.id }.toSet() || current.any { expectedRevisions[it.id] != it.revision }) return@withTransaction WriteResult.Conflict(current)
            val byId = current.associateBy { it.id }
            val now = clock.nowEpochMillis()
            val saved = orderedIds.mapIndexed { index, id -> byId.getValue(id).copy(position = index.toLong(), revision = byId.getValue(id).revision + 1, updatedAtEpochMillis = now) }
            saved.forEach { dao.putItem(encodeItem(it)) }
            touchList(dao, parent, now)
            WriteResult.Saved(saved)
        }
    }
    suspend fun recoveryState(id: RecordId): Pair<Long?, Boolean> {
        val row = database.records().getList(id.value)
        return row?.revision to (row?.deleted ?: false)
    }
    suspend fun itemRecoveryState(id: RecordId): Pair<Long?, Boolean> {
        val row = database.records().getItem(id.value)
        return row?.revision to (row?.deleted ?: false)
    }

    private suspend fun touchList(dao: ListsDao, parent: TaskListEntity, now: Long) {
        val value = decodeList(parent).copy(revision = parent.revision + 1, updatedAtEpochMillis = now)
        dao.putList(encodeList(value))
    }
    private fun rejected(field: String, code: String, message: String) = WriteResult.Rejected(listOf(ValidationIssue(field, code, message)))
    private fun decodeList(row: TaskListEntity): TaskList {
        val value = json.decodeFromString<TaskList>(row.payload)
        check(value.id.value == row.id && value.revision == row.revision && RecordValidators.title(value.title) is ValidationResult.Valid) { "Invalid local list" }
        return value
    }
    private fun decodeItem(row: ListItemEntity): ListItem {
        val value = json.decodeFromString<ListItem>(row.payload)
        check(value.id.value == row.id && value.listId.value == row.listId && value.revision == row.revision && RecordValidators.listItem(value) is ValidationResult.Valid) { "Invalid local item" }
        return value
    }
    private fun encodeList(v: TaskList) = TaskListEntity(v.id.value, v.title, json.encodeToString(v), v.revision, v.createdAtEpochMillis, v.updatedAtEpochMillis, v.archived)
    private fun encodeItem(v: ListItem) = ListItemEntity(v.id.value, v.listId.value, json.encodeToString(v), v.revision, v.position, v.createdAtEpochMillis, v.updatedAtEpochMillis)
    private suspend fun <T> safely(operation: String, block: suspend () -> WriteResult<T>): WriteResult<T> = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { WriteResult.Failed(AppError(feature = "lists", operation = operation, code = "LOCAL_STORAGE_FAILED", retryable = true, userMessage = "Lists could not access local storage. Your changes are still in the editor. Retry or copy them.", traceId = UUID.randomUUID().toString())) }
}
