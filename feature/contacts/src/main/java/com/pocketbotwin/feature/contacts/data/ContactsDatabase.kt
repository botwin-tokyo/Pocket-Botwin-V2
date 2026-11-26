package com.pocketbotwin.feature.contacts.data

import android.content.Context
import androidx.room.*
import com.pocketbotwin.core.contracts.ContactsRepository
import com.pocketbotwin.core.contracts.Clock
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.contacts.domain.ContactImportHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Entity(tableName = "contacts", indices = [Index("archived"), Index("updatedAtEpochMillis")])
data class ContactsEntity(
    @PrimaryKey val id: String,
    val title: String,
    val payload: String,
    val revision: Long,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val archived: Boolean = false,
    val deleted: Boolean = false,
)

@Entity(tableName = "contact_import_history", primaryKeys = ["contactId", "revision"])
data class ContactImportHistoryEntity(val contactId: String, val revision: Long, val previousPayload: String)

@Dao
interface ContactsDao {
    @Query("SELECT * FROM contacts WHERE deleted = 0 ORDER BY title COLLATE NOCASE")
    fun observe(): Flow<List<ContactsEntity>>
    @Query("SELECT * FROM contacts WHERE id = :id LIMIT 1") suspend fun get(id: String): ContactsEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(value: ContactsEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun rememberImport(value: ContactImportHistoryEntity)
    @Query("SELECT * FROM contact_import_history WHERE contactId = :id ORDER BY revision DESC LIMIT 1") suspend fun previousImport(id: String): ContactImportHistoryEntity?
    @Query("DELETE FROM contact_import_history WHERE contactId = :id") suspend fun clearImportHistory(id: String)
}

/** Schema 1 is the first release. Add explicit migrations for every future schema; never reset user data. */
@Database(entities = [ContactsEntity::class, ContactImportHistoryEntity::class, ContactsJournalEntity::class, ContactsInboxEntity::class, ContactsConflictEntity::class, ContactsJournalControl::class], version = 2, exportSchema = true)
abstract class ContactsDatabase : RoomDatabase() {
    abstract fun journal(): ContactsJournalDao
    abstract fun records(): ContactsDao
    companion object {
        fun open(context: Context, demo: Boolean = false): ContactsDatabase = Room.databaseBuilder(
            context.applicationContext, ContactsDatabase::class.java,
            if (demo) "demo_contacts_v1.db" else "local_contacts_v1.db",
        ).addMigrations(ContactsJournalSchema.migration).addCallback(ContactsJournalSchema.callback).build()
    }
}

class RoomContactsRepository(
    private val database: ContactsDatabase,
    private val clock: Clock = object : Clock { override fun nowEpochMillis() = System.currentTimeMillis() },
) : ContactsRepository, ContactImportHistory {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val replication: com.pocketbotwin.core.contracts.ReplicatedFeatureStore by lazy { ContactsReplicationStore(database, this) }
    override fun observeContacts(): Flow<List<Contact>> = database.records().observe().map { rows -> rows.map { decode(it) } }
    override suspend fun get(id: RecordId): Contact? = database.records().get(id.value)?.takeUnless { it.deleted }?.let(::decode)

    override suspend fun save(contact: Contact, expectedRevision: Long): WriteResult<Contact> = safely("save") {
        val proposed = contact
        val issue = com.pocketbotwin.feature.contacts.domain.ContactValidation.error(proposed.displayName, proposed.phones.map { it.value }, proposed.emails.map { it.value }, proposed.notes)
        if (issue != null) return@safely WriteResult.Rejected(listOf(ValidationIssue("record", "INVALID", issue)))
        val validation = RecordValidators.contact(proposed)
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
                    dao.clearImportHistory(id.value)
                    
                    WriteResult.Saved(Unit)
                }
            }
        }
    }

    override suspend fun saveReviewedImport(contact: Contact, expectedRevision: Long): WriteResult<Contact> = safely("import_selected") {
        database.withTransaction {
            val dao = database.records()
            val before = dao.get(contact.id.value)?.takeUnless { it.deleted }
            val result = save(contact, expectedRevision)
            if (result is WriteResult.Saved && before != null) dao.rememberImport(ContactImportHistoryEntity(contact.id.value, result.value.revision, before.payload))
            result
        }
    }
    override suspend fun previousImport(id: RecordId): Contact? {
        val history = database.records().previousImport(id.value) ?: return null
        val current = database.records().get(id.value) ?: return null
        return if (!current.deleted && current.revision == history.revision) json.decodeFromString<Contact>(history.previousPayload) else null
    }
    override suspend fun restorePreviousImport(id: RecordId, expectedRevision: Long): WriteResult<Contact> = safely("undo_import") {
        database.withTransaction {
            val dao = database.records()
            val old = dao.get(id.value)?.takeUnless { it.deleted } ?: return@withTransaction WriteResult.Missing
            if (old.revision != expectedRevision) return@withTransaction WriteResult.Conflict(decode(old))
            val history = dao.previousImport(id.value) ?: return@withTransaction WriteResult.Missing
            if (history.revision != old.revision) return@withTransaction WriteResult.Rejected(listOf(ValidationIssue("revision", "EDITED_AFTER_IMPORT", "This contact has edits after the import. Review and edit its fields rather than undoing those changes.")))
            val previous = json.decodeFromString<Contact>(history.previousPayload)
            val restored = previous.copy(revision = old.revision + 1, updatedAtEpochMillis = clock.nowEpochMillis())
            dao.put(encode(restored)); dao.clearImportHistory(id.value)
            WriteResult.Saved(restored)
        }
    }

    /** Recovery reads deletion identity without exposing cleared content or resurrecting a row. */
    suspend fun recoveryState(id: RecordId): Pair<Long?, Boolean> {
        val row = database.records().get(id.value)
        return row?.revision to (row?.deleted ?: false)
    }

    private fun decode(row: ContactsEntity): Contact {
        val value = json.decodeFromString<Contact>(row.payload)
        check(value.id.value == row.id && value.revision == row.revision && RecordValidators.contact(value) is ValidationResult.Valid) { "Invalid local record" }
        return value
    }
    private fun encode(value: Contact) = ContactsEntity(id = value.id.value, title = value.displayName, payload = json.encodeToString(value), revision = value.revision, createdAtEpochMillis = value.createdAtEpochMillis, updatedAtEpochMillis = value.updatedAtEpochMillis, archived = value.archived, )
    private suspend fun <T> safely(operation: String, block: suspend () -> WriteResult<T>): WriteResult<T> = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { WriteResult.Failed(storageError(operation)) }

    private fun storageError(operation: String) = AppError(feature = "contacts", operation = operation, code = "LOCAL_STORAGE_FAILED", retryable = true, userMessage = "Contacts could not access local storage. Your editor has been kept; retry or copy your changes.", traceId = UUID.randomUUID().toString())
}
