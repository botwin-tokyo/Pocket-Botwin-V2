package com.pocketbotwin.feature.calendar.data

import android.content.Context
import androidx.room.*
import com.pocketbotwin.core.contracts.CalendarRepository
import com.pocketbotwin.core.contracts.Clock
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Entity(tableName = "events", indices = [Index("archived"), Index("updatedAtEpochMillis")])
data class CalendarEntity(
    @PrimaryKey val id: String,
    val title: String,
    val payload: String,
    val revision: Long,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val archived: Boolean = false,
    val deleted: Boolean = false,
    val sortKey: Long = 0,
)

@Dao
interface CalendarDao {
    @Query("SELECT * FROM events WHERE deleted = 0 ORDER BY sortKey ASC")
    fun observe(): Flow<List<CalendarEntity>>
    @Query("SELECT * FROM events WHERE id = :id LIMIT 1") suspend fun get(id: String): CalendarEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(value: CalendarEntity)
}

/** Schema 1 is the first release. Add explicit migrations for every future schema; never reset user data. */
@Database(entities = [CalendarEntity::class, CalendarJournalEntity::class, CalendarInboxEntity::class, CalendarConflictEntity::class, CalendarJournalControl::class], version = 2, exportSchema = true)
abstract class CalendarDatabase : RoomDatabase() {
    abstract fun journal(): CalendarJournalDao
    abstract fun records(): CalendarDao
    companion object {
        fun open(context: Context, demo: Boolean = false): CalendarDatabase = Room.databaseBuilder(
            context.applicationContext, CalendarDatabase::class.java,
            if (demo) "demo_calendar_v1.db" else "local_calendar_v1.db",
        ).addMigrations(CalendarJournalSchema.migration).addCallback(CalendarJournalSchema.callback).build()
    }
}

class RoomCalendarRepository(
    private val database: CalendarDatabase,
    private val clock: Clock = object : Clock { override fun nowEpochMillis() = System.currentTimeMillis() },
) : CalendarRepository {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val replication: com.pocketbotwin.core.contracts.ReplicatedFeatureStore by lazy { CalendarReplicationStore(database, this) }
    override fun observeEvents(): Flow<List<CalendarEvent>> = database.records().observe().map { rows -> rows.map { decode(it) } }
    override suspend fun get(id: RecordId): CalendarEvent? = database.records().get(id.value)?.takeUnless { it.deleted }?.let(::decode)

    override suspend fun save(event: CalendarEvent, expectedRevision: Long): WriteResult<CalendarEvent> = safely("save") {
        val proposed = event
        val issue = com.pocketbotwin.feature.calendar.domain.EventValidation.titleError(proposed.title) ?: if (proposed.notes.length > 100_000 || proposed.location.length > 2_000 || proposed.reminderMinutesBefore?.let { it !in 0..525600 } == true) "Check event field limits." else null
        if (issue != null) return@safely WriteResult.Rejected(listOf(ValidationIssue("record", "INVALID", issue)))
        val validation = RecordValidators.event(proposed)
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
                    
                    WriteResult.Saved(Unit)
                }
            }
        }
    }

    /** Recovery reads deletion identity without exposing cleared content or resurrecting a row. */
    suspend fun recoveryState(id: RecordId): Pair<Long?, Boolean> {
        val row = database.records().get(id.value)
        return row?.revision to (row?.deleted ?: false)
    }

    private fun decode(row: CalendarEntity): CalendarEvent {
        val value = json.decodeFromString<CalendarEvent>(row.payload)
        check(value.id.value == row.id && value.revision == row.revision && RecordValidators.event(value) is ValidationResult.Valid) { "Invalid local record" }
        return value
    }
    private fun encode(value: CalendarEvent) = CalendarEntity(id = value.id.value, title = value.title, payload = json.encodeToString(value), revision = value.revision, createdAtEpochMillis = value.createdAtEpochMillis, updatedAtEpochMillis = value.updatedAtEpochMillis, archived = value.archived, sortKey = when (val s = value.schedule) { is EventSchedule.Timed -> s.startEpochMillis; is EventSchedule.AllDay -> java.time.LocalDate.parse(s.startDate).toEpochDay() * 86_400_000 }, )
    private suspend fun <T> safely(operation: String, block: suspend () -> WriteResult<T>): WriteResult<T> = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { WriteResult.Failed(storageError(operation)) }

    private fun storageError(operation: String) = AppError(feature = "calendar", operation = operation, code = "LOCAL_STORAGE_FAILED", retryable = true, userMessage = "Calendar could not access local storage. Your editor has been kept; retry or copy your changes.", traceId = UUID.randomUUID().toString())
}
