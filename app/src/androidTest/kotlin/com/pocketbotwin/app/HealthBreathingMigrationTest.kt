package com.pocketbotwin.app
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.BreathSession
import com.pocketbotwin.core.contracts.HealthExportRecord
import com.pocketbotwin.feature.breathing.BreathingStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
class HealthBreathingMigrationTest {
    @Test fun v1SessionsSurviveUpgradeAndDeletionIsDurable()=runBlocking {
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val directory=File(base.noBackupFilesDir,"health-migration-test-${UUID.randomUUID()}").apply {mkdirs()}
        val context=object:ContextWrapper(base){override fun getNoBackupFilesDir()=directory}
        val file=File(directory,"breathing.db")
        val session=BreathSession("fixture",1794260000000)
        SQLiteDatabase.openOrCreateDatabase(file,null).use {db ->
            db.execSQL("CREATE TABLE sessions(id TEXT PRIMARY KEY, fingerprint TEXT UNIQUE, summary TEXT NOT NULL, payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE notes(id TEXT PRIMARY KEY,payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE reminders(id TEXT PRIMARY KEY,payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE receipts(id INTEGER PRIMARY KEY AUTOINCREMENT,at INTEGER NOT NULL,imported INTEGER NOT NULL)")
            db.execSQL("INSERT INTO sessions(id,summary,payload) VALUES (?,?,?)",arrayOf("fixture","""{"id":"fixture","at":1794260000000,"title":"Fixture","source":"MANUAL","status":"SAVED","metrics":{},"tags":[],"trialCount":0}""",Json.encodeToString(session)))
            db.version=1
        }
        try {
            val first=BreathingStore(context)
            try {first.load();assertEquals("fixture",first.get("fixture")?.id);first.delete("fixture")}finally {first.close()}
            val reopened=BreathingStore(context)
            try {val rows=mutableListOf<HealthExportRecord>();reopened.serverExport.snapshot {rows+=it}
                assertTrue(rows.single().deleted);assertEquals("fixture",rows.single().identity)
            }finally {reopened.close()}
        }finally {base.deleteDatabase(file.absolutePath);directory.delete()}
    }
}
