package com.pocketbotwin.feature.meetings

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Device-only migration qualification; no claim this has run without an Android test device. */
@RunWith(AndroidJUnit4::class)
class MeetingWorkflowMigrationTest {
    @Test fun versionOneMeetingSurvivesAndOperationCheckpointsPersist() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "meeting-migration-${System.nanoTime()}.db"
        val file = context.getDatabasePath(name); file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS meetings (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, transcript TEXT NOT NULL, transcriptRevision INTEGER NOT NULL, revision INTEGER NOT NULL, summary TEXT NOT NULL, summaryTranscriptRevision INTEGER, noteId TEXT, source TEXT NOT NULL, updatedAtMillis INTEGER NOT NULL)")
            db.execSQL("INSERT INTO meetings VALUES ('old','Planning','Saved transcript',1,1,'',NULL,NULL,'reviewed-text',1)")
            db.version = 1
        }
        val database = Room.databaseBuilder(context, MeetingDatabase::class.java, name).addMigrations(MeetingDatabase.MIGRATION_1_2).build()
        try {
            assertEquals("Saved transcript", database.meetings().get("old")!!.transcript)
            val operation = MeetingNoteOperation("stable", "old", "meeting-old", "digest")
            database.meetings().prepareOperation(operation)
            database.meetings().checkpoint(operation.id, "NOTE_SAVED", 2)
            assertEquals("NOTE_SAVED", database.meetings().prepareOperation(operation).stage)
            assertEquals(1, database.meetings().operations("old").size)
        } finally { database.close(); context.deleteDatabase(name) }
    }
}
