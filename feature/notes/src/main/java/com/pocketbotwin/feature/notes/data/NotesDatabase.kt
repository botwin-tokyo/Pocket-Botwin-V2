package com.pocketbotwin.feature.notes.data

import android.content.Context
import androidx.room.*
import com.pocketbotwin.core.contracts.NoteRepository
import com.pocketbotwin.core.contracts.Clock
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Entity(tableName = "notes", indices = [Index("archived"), Index("updatedAtEpochMillis")])
data class NotesEntity(
    @PrimaryKey val id: String,
    val title: String,
    val payload: String,
    val revision: Long,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val archived: Boolean = false,
    val deleted: Boolean = false,
    val pinned: Boolean = false,
)

@Entity(tableName = "note_revisions", primaryKeys = ["noteId", "revision"])
data class NoteRevisionEntity(val noteId: String, val revision: Long, val payload: String, val savedAtEpochMillis: Long)

@Dao
interface NotesDao {
    @Query("SELECT * FROM notes WHERE deleted = 0 ORDER BY pinned DESC, updatedAtEpochMillis DESC")
    fun observe(): Flow<List<NotesEntity>>
    @Query("SELECT * FROM notes WHERE id = :id LIMIT 1") suspend fun get(id: String): NotesEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(value: NotesEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertRevision(revision: NoteRevisionEntity)
    @Query("SELECT * FROM note_revisions WHERE noteId = :id ORDER BY revision DESC") suspend fun revisions(id: String): List<NoteRevisionEntity>
    @Query("DELETE FROM note_revisions WHERE noteId = :id") suspend fun deleteRevisions(id: String)
}

/** Schema 1 is the first release. Add explicit migrations for every future schema; never reset user data. */
@Database(entities = [NotesEntity::class, NoteRevisionEntity::class, NotesJournalEntity::class, NotesInboxEntity::class, NotesConflictEntity::class, NotesJournalControl::class], version = 2, exportSchema = true)
abstract class NotesDatabase : RoomDatabase() {
    abstract fun journal(): NotesJournalDao
    abstract fun records(): NotesDao
    companion object {
        fun open(context: Context, demo: Boolean = false): NotesDatabase = Room.databaseBuilder(
            context.applicationContext, NotesDatabase::class.java,
            if (demo) "demo_notes_v1.db" else "local_notes_v1.db",
        ).addMigrations(NotesJournalSchema.migration).addCallback(NotesJournalSchema.callback).build()
    }
}

class RoomNotesRepository(
    private val database: NotesDatabase,
    private val clock: Clock = object : Clock { override fun nowEpochMillis() = System.currentTimeMillis() },
) : NoteRepository {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val replication: com.pocketbotwin.core.contracts.ReplicatedFeatureStore by lazy { NotesReplicationStore(database, this) }
    override fun observeNotes(): Flow<List<Note>> = database.records().observe().map { rows -> rows.map { decode(it) } }
    override suspend fun get(id: RecordId): Note? = database.records().get(id.value)?.takeUnless { it.deleted }?.let(::decode)

    override suspend fun save(note: Note, expectedRevision: Long): WriteResult<Note> = safely("save") {
        val proposed = note
        val issue = com.pocketbotwin.feature.notes.domain.NoteValidation.error(proposed.title, proposed.body)
        if (issue != null) return@safely WriteResult.Rejected(listOf(ValidationIssue("record", "INVALID", issue)))
        val validation = RecordValidators.note(proposed)
        if (validation is ValidationResult.Invalid) return@safely WriteResult.Rejected(validation.issues)
        val value = (validation as ValidationResult.Valid).value
        database.withTransaction {
            val dao = database.records()
            val old = dao.get(value.id.value)
            when {
                old?.deleted == true -> WriteResult.Missing
                old == null && expectedRevision != 0L -> WriteResult.Missing
                old != null && old.revision != expectedRevision -> WriteResult.Conflict(decode(old))
                else -> {
                    val now = clock.nowEpochMillis()
                    val saved = value.copy(revision = (old?.revision ?: 0) + 1, createdAtEpochMillis = old?.createdAtEpochMillis ?: now, updatedAtEpochMillis = now)
                    dao.put(encode(saved))
                    dao.insertRevision(NoteRevisionEntity(saved.id.value, saved.revision, json.encodeToString(saved), now))
                    WriteResult.Saved(saved)
                }
            }
        }
    }

    override suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit> = safely("delete") {
        database.withTransaction {
            val dao = database.records()
            val old = dao.get(id.value)
            when {
                old == null || old.deleted -> WriteResult.Missing
                old.revision != expectedRevision -> WriteResult.Rejected(listOf(ValidationIssue("revision", "STALE_REVISION", "This record changed. Review the latest version before deleting.")))
                else -> {
                    // Keep only deletion identity/revision; erase content and any note history locally.
                    dao.put(old.copy(title = "", payload = "", revision = old.revision + 1, updatedAtEpochMillis = clock.nowEpochMillis(), deleted = true))
                    dao.deleteRevisions(id.value)
                    WriteResult.Saved(Unit)
                }
            }
        }
    }

    /** A local history projection; requesting it does not alter or restore the current note. */
    suspend fun revisions(id: RecordId): List<Note> = database.records().revisions(id.value).map { json.decodeFromString<Note>(it.payload) }

    /** Recovery reads deletion identity without exposing cleared content or resurrecting a row. */
    suspend fun recoveryState(id: RecordId): Pair<Long?, Boolean> {
        val row = database.records().get(id.value)
        return row?.revision to (row?.deleted ?: false)
    }

    private fun decode(row: NotesEntity): Note {
        val value = json.decodeFromString<Note>(row.payload)
        check(value.id.value == row.id && value.revision == row.revision && RecordValidators.note(value) is ValidationResult.Valid) { "Invalid local record" }
        return value
    }
    private fun encode(value: Note) = NotesEntity(id = value.id.value, title = value.title, payload = json.encodeToString(value), revision = value.revision, createdAtEpochMillis = value.createdAtEpochMillis, updatedAtEpochMillis = value.updatedAtEpochMillis, archived = value.archived, pinned = value.pinned, )
    private suspend fun <T> safely(operation: String, block: suspend () -> WriteResult<T>): WriteResult<T> = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { WriteResult.Failed(storageError(operation)) }

    private fun storageError(operation: String) = AppError(feature = "notes", operation = operation, code = "LOCAL_STORAGE_FAILED", retryable = true, userMessage = "Notes could not access local storage. Your editor has been kept; retry or copy your changes.", traceId = UUID.randomUUID().toString())
}
