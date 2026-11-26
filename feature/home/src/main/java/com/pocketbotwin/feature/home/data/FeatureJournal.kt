package com.pocketbotwin.feature.home.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Owned by this feature database. Journal and inbox are committed with their record writes. */
@Entity(tableName="mutation_journal", indices=[Index(value=["operationId"], unique=true)])
data class HomeJournalEntity(@PrimaryKey(autoGenerate=true) val sequence:Long=0, val operationId:String, val kind:String, val recordId:String, val baseRevision:Long, val revision:Long, val payload:String, val deleted:Boolean, val changedAt:Long)
@Entity(tableName="inbox_receipts")
data class HomeInboxEntity(@PrimaryKey val operationId:String, val digest:String, val disposition:String)
@Entity(tableName="sync_conflicts")
data class HomeConflictEntity(@PrimaryKey val operationId:String, val payload:String)
@Entity(tableName="journal_control")
data class HomeJournalControl(@PrimaryKey val id:Int=1, val suppress:Boolean=false)
@Dao interface HomeJournalDao {
    @Query("SELECT * FROM mutation_journal WHERE sequence > :after ORDER BY sequence LIMIT :limit") suspend fun changes(after:Long,limit:Int):List<HomeJournalEntity>
    @Query("SELECT * FROM journal_control WHERE id=1") suspend fun control():HomeJournalControl?
    @Query("SELECT * FROM sync_conflicts WHERE operationId=:key") suspend fun metadata(key:String):HomeConflictEntity?
    @Upsert suspend fun metadata(value:HomeConflictEntity)
    @Query("SELECT * FROM inbox_receipts WHERE operationId=:operationId") suspend fun receipt(operationId:String):HomeInboxEntity?
    @Insert(onConflict=OnConflictStrategy.ABORT) suspend fun receipt(value:HomeInboxEntity)
    @Insert(onConflict=OnConflictStrategy.ABORT) suspend fun conflict(value:HomeConflictEntity)
    @Query("SELECT * FROM sync_conflicts WHERE operationId LIKE 'conflict:%'") suspend fun conflicts():List<HomeConflictEntity>
    @Query("UPDATE journal_control SET suppress=:suppress WHERE id=1") suspend fun suppress(suppress:Boolean)
}
object HomeJournalSchema {
    val statements:List<String> = listOf(
        """CREATE TABLE IF NOT EXISTS `mutation_journal` (`sequence` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `operationId` TEXT NOT NULL, `kind` TEXT NOT NULL, `recordId` TEXT NOT NULL, `baseRevision` INTEGER NOT NULL, `revision` INTEGER NOT NULL, `payload` TEXT NOT NULL, `deleted` INTEGER NOT NULL, `changedAt` INTEGER NOT NULL)""",
        """CREATE UNIQUE INDEX IF NOT EXISTS `index_mutation_journal_operationId` ON `mutation_journal` (`operationId`)""",
        """CREATE TABLE IF NOT EXISTS `inbox_receipts` (`operationId` TEXT NOT NULL, `digest` TEXT NOT NULL, `disposition` TEXT NOT NULL, PRIMARY KEY(`operationId`))""",
        """CREATE TABLE IF NOT EXISTS `sync_conflicts` (`operationId` TEXT NOT NULL, `payload` TEXT NOT NULL, PRIMARY KEY(`operationId`))""",
        """CREATE TABLE IF NOT EXISTS `journal_control` (`id` INTEGER NOT NULL, `suppress` INTEGER NOT NULL, PRIMARY KEY(`id`))""",
        """INSERT OR IGNORE INTO journal_control(id, suppress) VALUES(1,0)""",
        """CREATE TRIGGER IF NOT EXISTS journal_conversations_insert AFTER INSERT ON conversations WHEN (SELECT suppress FROM journal_control WHERE id=1)=0 BEGIN INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) VALUES(lower(hex(randomblob(16))),'CONVERSATION',NEW.id,MAX(NEW.revision-1,0),NEW.revision,NEW.payload,0,NEW.updatedAt); END""",
        """CREATE TRIGGER IF NOT EXISTS journal_conversations_update AFTER UPDATE ON conversations WHEN (SELECT suppress FROM journal_control WHERE id=1)=0 AND (NEW.revision != OLD.revision OR NEW.payload != OLD.payload) BEGIN INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) VALUES(lower(hex(randomblob(16))),'CONVERSATION',NEW.id,OLD.revision,NEW.revision,NEW.payload,0,NEW.updatedAt); END""",
        """CREATE TRIGGER IF NOT EXISTS journal_conversations_delete BEFORE DELETE ON conversations WHEN (SELECT suppress FROM journal_control WHERE id=1)=0 BEGIN DELETE FROM mutation_journal WHERE kind='CONVERSATION' AND recordId=OLD.id; INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) VALUES(lower(hex(randomblob(16))),'CONVERSATION',OLD.id,OLD.revision,OLD.revision+1,'',1,OLD.updatedAt); END"""
    )
    val migration = object:Migration(1,2) { override fun migrate(db:SupportSQLiteDatabase) {
        statements.forEach(db::execSQL)
        db.execSQL("""INSERT INTO mutation_journal(operationId,kind,recordId,baseRevision,revision,payload,deleted,changedAt) SELECT lower(hex(randomblob(16))),'CONVERSATION',id,0,revision,payload,0,updatedAt FROM conversations""")
    } }
    val callback = object:RoomDatabase.Callback() { override fun onCreate(db:SupportSQLiteDatabase) { statements.forEach(db::execSQL) } }
}
