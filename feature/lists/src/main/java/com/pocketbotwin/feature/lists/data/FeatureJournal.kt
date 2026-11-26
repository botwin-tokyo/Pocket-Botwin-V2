package com.pocketbotwin.feature.lists.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Owned by this feature database. Journal and inbox are committed with their record writes. */
@Entity(tableName="mutation_journal", indices=[Index(value=["operationId"], unique=true)])
data class ListsJournalEntity(@PrimaryKey(autoGenerate=true) val sequence:Long=0, val operationId:String, val kind:String, val recordId:String, val baseRevision:Long, val revision:Long, val payload:String, val deleted:Boolean, val changedAt:Long)
@Entity(tableName="inbox_receipts")
data class ListsInboxEntity(@PrimaryKey val operationId:String, val digest:String, val disposition:String)
@Entity(tableName="sync_conflicts")
data class ListsConflictEntity(@PrimaryKey val operationId:String, val payload:String)
@Entity(tableName="journal_control")
data class ListsJournalControl(@PrimaryKey val id:Int=1, val suppress:Boolean=false)
@Dao interface ListsJournalDao {
    @Query("SELECT * FROM mutation_journal WHERE sequence > :after ORDER BY sequence LIMIT :limit") suspend fun changes(after:Long,limit:Int):List<ListsJournalEntity>
    @Query("SELECT * FROM mutation_journal WHERE sequence > :after AND recordId IN (:recordIds) ORDER BY sequence LIMIT :limit") suspend fun selectedChanges(after:Long,limit:Int,recordIds:Set<String>):List<ListsJournalEntity>
    @Query("SELECT * FROM mutation_journal WHERE sequence=:sequence") suspend fun change(sequence:Long):ListsJournalEntity?
    @Query("SELECT * FROM sync_conflicts WHERE operationId=:key") suspend fun metadata(key:String):ListsConflictEntity?
    @Upsert suspend fun metadata(value:ListsConflictEntity)
    @Query("SELECT * FROM inbox_receipts WHERE operationId=:operationId") suspend fun receipt(operationId:String):ListsInboxEntity?
    @Insert(onConflict=OnConflictStrategy.ABORT) suspend fun receipt(value:ListsInboxEntity)
    @Insert(onConflict=OnConflictStrategy.ABORT) suspend fun conflict(value:ListsConflictEntity)
    @Query("SELECT * FROM sync_conflicts WHERE operationId LIKE 'conflict:%'") suspend fun conflicts():List<ListsConflictEntity>
    @Query("UPDATE journal_control SET suppress=:suppress WHERE id=1") suspend fun suppress(suppress:Boolean)
}
object ListsJournalSchema {
    val statements:List<String> = listOf(
        """CREATE TABLE IF NOT EXISTS `mutation_journal` (`sequence` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `operationId` TEXT NOT NULL, `kind` TEXT NOT NULL, `recordId` TEXT NOT NULL, `baseRevision` INTEGER NOT NULL, `revision` INTEGER NOT NULL, `payload` TEXT NOT NULL, `deleted` INTEGER NOT NULL, `changedAt` INTEGER NOT NULL)""",
        """CREATE UNIQUE INDEX IF NOT EXISTS `index_mutation_journal_operationId` ON `mutation_journal` (`operationId`)""",
        """CREATE TABLE IF NOT EXISTS `inbox_receipts` (`operationId` TEXT NOT NULL, `digest` TEXT NOT NULL, `disposition` TEXT NOT NULL, PRIMARY KEY(`operationId`))""",
        """CREATE TABLE IF NOT EXISTS `sync_conflicts` (`operationId` TEXT NOT NULL, `payload` TEXT NOT NULL, PRIMARY KEY(`operationId`))""",
        """CREATE TABLE IF NOT EXISTS `journal_control` (`id` INTEGER NOT NULL, `suppress` INTEGER NOT NULL, PRIMARY KEY(`id`))""",
        """INSERT OR IGNORE INTO journal_control(id, suppress) VALUES(1,0)""",
        """CREATE TRIGGER IF NOT EXISTS journal_task_lists_insert AFTER INSERT ON task_lists WHEN (SELECT suppress FROM journal_control WHERE id=1)=0 BEGIN DELETE FROM mutation_journal WHERE kind='TASK_LIST' AND recordId=NEW.id AND NEW.deleted=1; INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) VALUES(lower(hex(randomblob(16))),'TASK_LIST',NEW.id,MAX(NEW.revision-1,0),NEW.revision,NEW.payload,NEW.deleted,NEW.updatedAtEpochMillis); END""",
        """CREATE TRIGGER IF NOT EXISTS journal_task_lists_update AFTER UPDATE ON task_lists WHEN (SELECT suppress FROM journal_control WHERE id=1)=0 AND (NEW.revision != OLD.revision OR NEW.payload != OLD.payload) BEGIN DELETE FROM mutation_journal WHERE kind='TASK_LIST' AND recordId=NEW.id AND NEW.deleted=1; INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) VALUES(lower(hex(randomblob(16))),'TASK_LIST',NEW.id,OLD.revision,NEW.revision,NEW.payload,NEW.deleted,NEW.updatedAtEpochMillis); END""",
        """CREATE TRIGGER IF NOT EXISTS journal_list_items_insert AFTER INSERT ON list_items WHEN (SELECT suppress FROM journal_control WHERE id=1)=0 BEGIN DELETE FROM mutation_journal WHERE kind='LIST_ITEM' AND recordId=NEW.id AND NEW.deleted=1; INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) VALUES(lower(hex(randomblob(16))),'LIST_ITEM',NEW.id,MAX(NEW.revision-1,0),NEW.revision,NEW.payload,NEW.deleted,NEW.updatedAtEpochMillis); END""",
        """CREATE TRIGGER IF NOT EXISTS journal_list_items_update AFTER UPDATE ON list_items WHEN (SELECT suppress FROM journal_control WHERE id=1)=0 AND (NEW.revision != OLD.revision OR NEW.payload != OLD.payload) BEGIN DELETE FROM mutation_journal WHERE kind='LIST_ITEM' AND recordId=NEW.id AND NEW.deleted=1; INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) VALUES(lower(hex(randomblob(16))),'LIST_ITEM',NEW.id,OLD.revision,NEW.revision,NEW.payload,NEW.deleted,NEW.updatedAtEpochMillis); END"""
    )
    val migration = object:Migration(1,2) { override fun migrate(db:SupportSQLiteDatabase) {
        statements.forEach(db::execSQL)
        db.execSQL("""INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) SELECT lower(hex(randomblob(16))),'TASK_LIST',id,0,revision,payload,deleted,updatedAtEpochMillis FROM task_lists""")
        db.execSQL("""INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) SELECT lower(hex(randomblob(16))),'LIST_ITEM',id,0,revision,payload,deleted,updatedAtEpochMillis FROM list_items""")
    } }
    val callback = object:RoomDatabase.Callback() { override fun onCreate(db:SupportSQLiteDatabase) { statements.forEach(db::execSQL) } }
}
