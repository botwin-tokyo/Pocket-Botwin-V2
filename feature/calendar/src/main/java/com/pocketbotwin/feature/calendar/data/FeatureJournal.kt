package com.pocketbotwin.feature.calendar.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Owned by this feature database. Journal and inbox are committed with their record writes. */
@Entity(tableName="mutation_journal", indices=[Index(value=["operationId"], unique=true)])
data class CalendarJournalEntity(@PrimaryKey(autoGenerate=true) val sequence:Long=0, val operationId:String, val kind:String, val recordId:String, val baseRevision:Long, val revision:Long, val payload:String, val deleted:Boolean, val changedAt:Long)
@Entity(tableName="inbox_receipts")
data class CalendarInboxEntity(@PrimaryKey val operationId:String, val digest:String, val disposition:String)
@Entity(tableName="sync_conflicts")
data class CalendarConflictEntity(@PrimaryKey val operationId:String, val payload:String)
@Entity(tableName="journal_control")
data class CalendarJournalControl(@PrimaryKey val id:Int=1, val suppress:Boolean=false)
@Dao interface CalendarJournalDao {
    @Query("SELECT * FROM mutation_journal WHERE sequence > :after ORDER BY sequence LIMIT :limit") suspend fun changes(after:Long,limit:Int):List<CalendarJournalEntity>
    @Query("SELECT * FROM mutation_journal WHERE sequence > :after AND recordId IN (:recordIds) ORDER BY sequence LIMIT :limit") suspend fun selectedChanges(after:Long,limit:Int,recordIds:Set<String>):List<CalendarJournalEntity>
    @Query("SELECT * FROM mutation_journal WHERE sequence=:sequence") suspend fun change(sequence:Long):CalendarJournalEntity?
    @Query("SELECT * FROM sync_conflicts WHERE operationId=:key") suspend fun metadata(key:String):CalendarConflictEntity?
    @Upsert suspend fun metadata(value:CalendarConflictEntity)
    @Query("SELECT * FROM inbox_receipts WHERE operationId=:operationId") suspend fun receipt(operationId:String):CalendarInboxEntity?
    @Insert(onConflict=OnConflictStrategy.ABORT) suspend fun receipt(value:CalendarInboxEntity)
    @Insert(onConflict=OnConflictStrategy.ABORT) suspend fun conflict(value:CalendarConflictEntity)
    @Query("SELECT * FROM sync_conflicts WHERE operationId LIKE 'conflict:%'") suspend fun conflicts():List<CalendarConflictEntity>
    @Query("UPDATE journal_control SET suppress=:suppress WHERE id=1") suspend fun suppress(suppress:Boolean)
}
object CalendarJournalSchema {
    val statements:List<String> = listOf(
        """CREATE TABLE IF NOT EXISTS `mutation_journal` (`sequence` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `operationId` TEXT NOT NULL, `kind` TEXT NOT NULL, `recordId` TEXT NOT NULL, `baseRevision` INTEGER NOT NULL, `revision` INTEGER NOT NULL, `payload` TEXT NOT NULL, `deleted` INTEGER NOT NULL, `changedAt` INTEGER NOT NULL)""",
        """CREATE UNIQUE INDEX IF NOT EXISTS `index_mutation_journal_operationId` ON `mutation_journal` (`operationId`)""",
        """CREATE TABLE IF NOT EXISTS `inbox_receipts` (`operationId` TEXT NOT NULL, `digest` TEXT NOT NULL, `disposition` TEXT NOT NULL, PRIMARY KEY(`operationId`))""",
        """CREATE TABLE IF NOT EXISTS `sync_conflicts` (`operationId` TEXT NOT NULL, `payload` TEXT NOT NULL, PRIMARY KEY(`operationId`))""",
        """CREATE TABLE IF NOT EXISTS `journal_control` (`id` INTEGER NOT NULL, `suppress` INTEGER NOT NULL, PRIMARY KEY(`id`))""",
        """INSERT OR IGNORE INTO journal_control(id, suppress) VALUES(1,0)""",
        """CREATE TRIGGER IF NOT EXISTS journal_events_insert AFTER INSERT ON events WHEN (SELECT suppress FROM journal_control WHERE id=1)=0 BEGIN DELETE FROM mutation_journal WHERE kind='CALENDAR_EVENT' AND recordId=NEW.id AND NEW.deleted=1; INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) VALUES(lower(hex(randomblob(16))),'CALENDAR_EVENT',NEW.id,MAX(NEW.revision-1,0),NEW.revision,NEW.payload,NEW.deleted,NEW.updatedAtEpochMillis); END""",
        """CREATE TRIGGER IF NOT EXISTS journal_events_update AFTER UPDATE ON events WHEN (SELECT suppress FROM journal_control WHERE id=1)=0 AND (NEW.revision != OLD.revision OR NEW.payload != OLD.payload) BEGIN DELETE FROM mutation_journal WHERE kind='CALENDAR_EVENT' AND recordId=NEW.id AND NEW.deleted=1; INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) VALUES(lower(hex(randomblob(16))),'CALENDAR_EVENT',NEW.id,OLD.revision,NEW.revision,NEW.payload,NEW.deleted,NEW.updatedAtEpochMillis); END"""
    )
    val migration = object:Migration(1,2) { override fun migrate(db:SupportSQLiteDatabase) {
        statements.forEach(db::execSQL)
        db.execSQL("""INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) SELECT lower(hex(randomblob(16))),'CALENDAR_EVENT',id,0,revision,payload,deleted,updatedAtEpochMillis FROM events""")
    } }
    val callback = object:RoomDatabase.Callback() { override fun onCreate(db:SupportSQLiteDatabase) { statements.forEach(db::execSQL) } }
}
