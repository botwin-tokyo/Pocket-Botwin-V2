package com.pocketbotwin.feature.health

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HealthDatabaseTest {
    private lateinit var db: HealthDatabase
    private lateinit var repo: RoomHealthRepository
    @Before fun setup() { db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), HealthDatabase::class.java).build(); repo=RoomHealthRepository(db) }
    @After fun close() { db.close() }
    private fun event(n: Long = 0) = HealthEvent("s/$n","s",n,1000+n,0,HeartRateSource.STANDARD_BLE,"heart_rate","Synthetic fixture",bpm=73,rawHex="0649")
    @Test fun identityAtomicityDeletionAndNoResurrection() = runBlocking {
        assertTrue(repo.append(event())); assertFalse(repo.append(event()))
        assertTrue(repo.append(event(1)))
        assertEquals(2,repo.observeDay(1,2000).first().summary.count.toInt())
        try { repo.append(event().copy(bpm=74)); fail("conflict accepted") } catch (_: IllegalArgumentException) { }
        assertEquals(2,repo.deleteSamples(1,2000))
        assertFalse(repo.append(event()))
        assertEquals(0,repo.observeDay(1,2000).first().summary.count.toInt())
        assertEquals("",db.dao().get("s/0")!!.payload)
    }
    @Test fun retentionPreservesDecodedSamplesAndExportRoundTrip() = runBlocking {
        repo.append(event()); repo.trimRaw(8L*86400000)
        assertNull(repo.observeDay(1,2000).first().samples.single().rawHex)
        val output=StringBuilder(); repo.export(1,2000,false,"UTC") { output.append(it) }
        assertEquals(0,repo.importArchive(output.toString().toByteArray()).added)
        assertEquals(1,repo.observeDay(1,2000).first().summary.count.toInt())
    }
    @Test fun interruptedSessionUsesLastCheckpoint() = runBlocking {
        repo.append(event())
        val reopened=RoomHealthRepository(db); reopened.initialize()
        assertEquals(1000L,db.dao().session("s")!!.endedAt)
        assertEquals("interrupted",reopened.observeDay(1,2000).first().gaps.single().kind)
    }
    @Test fun legacyImportIsTransactionalAndIdempotent() = runBlocking {
        val line="""{"source":"android_ble_observer","observation_session_id":"fixture","received_at_epoch_millis":1000,"kind":"heart_rate","heart_rate":{"value":73}}"""+"\n"
        assertEquals(1,repo.importObserver(line.toByteArray()).added)
        assertEquals(0,repo.importObserver(line.toByteArray()).added)
        assertEquals(HeartRateSource.IMPORTED_OBSERVER,repo.observeDay(1,2000).first().samples.single().source)
    }
    @Test fun realFileReopensWithoutLosingSamples() = runBlocking {
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        val file=java.io.File(context.cacheDir,"health-test-${java.util.UUID.randomUUID()}.db")
        var disk=Room.databaseBuilder(context,HealthDatabase::class.java,file.absolutePath).build()
        try {
            RoomHealthRepository(disk).append(event())
            disk.close()
            disk=Room.databaseBuilder(context,HealthDatabase::class.java,file.absolutePath).build()
            val reopened=RoomHealthRepository(disk);reopened.initialize()
            assertEquals(73,reopened.observeDay(1,2000).first().samples.single().bpm)
            assertEquals(HeartRateSource.STANDARD_BLE,reopened.observeDay(1,2000).first().gaps.single().source)
        } finally {disk.close();context.deleteDatabase(file.absolutePath)}
    }
    @Test fun clockRollbackStillUsesLastDurableEvent() = runBlocking {
        repo.append(event());repo.append(event(1).copy(receivedAt=500))
        RoomHealthRepository(db).initialize()
        assertEquals(500L,db.dao().session("s")!!.endedAt)
    }
    @Test fun exportFailureDoesNotDeleteSamples() = runBlocking {
        repo.append(event())
        try {repo.export(1,2000,false,"UTC") {throw java.io.IOException("Synthetic full disk")};fail("expected export failure")}
        catch(_:java.io.IOException){}
        assertEquals(1,repo.observeDay(1,2000).first().summary.count.toInt())
    }

    @Test fun slotClaimsCompletionAndRestartAreDurable() = runBlocking {
        val run=HealthRun("run",1000,anchorAt=1000,anchorElapsed=0,bootId="test")
        repo.saveRun(run)
        val attempt=HealthAttempt("a",run.id,0,0,1000,0,"test")
        assertTrue(repo.claimAttempt(attempt))
        assertFalse(repo.claimAttempt(attempt.copy(id="duplicate")))
        assertTrue(repo.beginAttempt("a",99,1001,1))
        assertFalse(repo.beginAttempt("a",100,1002,2))
        try { repo.finishAttempt("a",HealthAttemptOutcome.SUCCESS,1003,"",event().copy(protocolSession=100)); fail("wrong session") }
        catch(_:IllegalArgumentException){}
        assertEquals(0,repo.observeDay(1,2000).first().summary.count.toInt())
        assertTrue(repo.finishAttempt("a",HealthAttemptOutcome.SUCCESS,1003,"",event().copy(protocolSession=99)))
        assertFalse(repo.finishAttempt("a",HealthAttemptOutcome.SUCCESS,1004,"",event().copy(protocolSession=99)))
        assertEquals("s/0",repo.getAttempt("a")!!.readingId)
        assertTrue(repo.claimAttempt(attempt.copy(id="b",slotIndex=1)))
        repo.beginAttempt("b",101,1004,4)
        val reopened=RoomHealthRepository(db);reopened.initialize()
        assertEquals(HealthRunState.INTERRUPTED,reopened.getRun("run")!!.state)
        assertEquals(HealthAttemptOutcome.INTERRUPTED,reopened.getAttempt("b")!!.outcome)
        assertFalse(reopened.claimAttempt(attempt.copy(id="c",slotIndex=2)))
        assertEquals(1,reopened.observeDay(1,2000).first().summary.count.toInt())
    }
    @Test fun migratesVersionOneWithoutChangingIdentity() = runBlocking { migrateFrom(1) }
    @Test fun migratesVersionTwoWithoutChangingIdentity() = runBlocking { migrateFrom(2) }
    private suspend fun migrateFrom(version: Int) {
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        val file=java.io.File(context.cacheDir,"health-v1-${java.util.UUID.randomUUID()}.db")
        val encoded=kotlinx.serialization.json.Json {encodeDefaults=true}.encodeToString(HealthEvent.serializer(),event().copy(rawHex=null))
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray()).joinToString("") {"%02x".format(it)}
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file,null).use { old ->
            old.execSQL("CREATE TABLE health_events (id TEXT NOT NULL PRIMARY KEY, sessionId TEXT NOT NULL, ordinal INTEGER NOT NULL, receivedAt INTEGER NOT NULL, bpm INTEGER, kind TEXT NOT NULL, payload TEXT NOT NULL, digest TEXT NOT NULL, raw TEXT, deleted INTEGER NOT NULL)")
            old.execSQL("CREATE INDEX index_health_events_receivedAt ON health_events(receivedAt)")
            old.execSQL("CREATE UNIQUE INDEX index_health_events_sessionId_ordinal ON health_events(sessionId,ordinal)")
            old.execSQL("CREATE TABLE health_sessions (id TEXT NOT NULL PRIMARY KEY, startedAt INTEGER NOT NULL, checkpoint INTEGER NOT NULL, endedAt INTEGER, reason TEXT)")
            old.execSQL("INSERT INTO health_events VALUES (?,?,?,?,?,?,?,?,?,?)",arrayOf<Any>("s/0","s",0,1000,73,"heart_rate",encoded,digest,"0649",0))
            if(version == 2) {
                old.execSQL("CREATE TABLE health_runs (id TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)")
                old.execSQL("CREATE TABLE health_attempts (id TEXT NOT NULL PRIMARY KEY, runId TEXT, generation INTEGER NOT NULL, slotIndex INTEGER, dueAt INTEGER NOT NULL, payload TEXT NOT NULL)")
                old.execSQL("CREATE INDEX index_health_attempts_dueAt ON health_attempts(dueAt)")
                old.execSQL("CREATE UNIQUE INDEX index_health_attempts_runId_generation_slotIndex ON health_attempts(runId,generation,slotIndex)")
            }
            old.version=version
        }
        val migrated=Room.databaseBuilder(context,HealthDatabase::class.java,file.absolutePath).addMigrations(HEALTH_MIGRATION_1_2, HEALTH_MIGRATION_2_3, HEALTH_MIGRATION_3_4, HEALTH_MIGRATION_4_5).build()
        try {
            val r=RoomHealthRepository(migrated);r.initialize()
            assertEquals(73,r.observeDay(1,2000).first().samples.single().bpm)
            assertFalse(r.append(event()))
            assertEquals(digest,migrated.dao().get("s/0")!!.digest)
        } finally {migrated.close();context.deleteDatabase(file.absolutePath)}
    }

    @Test fun scheduledArchivePreservesLinksAndDeletionCannotResurrect()=runBlocking {
        repo.saveRun(HealthRun("run",1000,anchorAt=1000,anchorElapsed=0,bootId="b"))
        repo.claimAttempt(HealthAttempt("a","run",0,0,1000,0,"b"))
        repo.beginAttempt("a",99,1001,1)
        repo.finishAttempt("a",HealthAttemptOutcome.SUCCESS,2001,"Saved",event().copy(receivedAt=2001,protocolSession=99))
        val output=StringBuilder();repo.export(1,2000,false,"UTC"){output.append(it)}
        val bytes=output.toString().toByteArray()
        val parsed=HealthImports.archive(bytes)
        assertEquals(0,parsed.rejected);assertEquals(1,parsed.attempts.size)
        assertEquals(2001L,parsed.events.single().receivedAt) // Cross-boundary linked result included.
        val other=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),HealthDatabase::class.java).build()
        try {
            val restored=RoomHealthRepository(other)
            assertEquals(3,restored.importArchive(bytes).added)
            assertEquals(HealthRunState.INTERRUPTED,restored.getRun("run")!!.state)
            assertEquals("s/0",restored.getAttempt("a")!!.readingId)
            assertEquals(0,restored.importArchive(bytes).added)
            restored.deleteSamples(1,3000)
            assertEquals(HealthAttemptOutcome.DELETED,restored.getAttempt("a")!!.outcome)
            assertNull(restored.getAttempt("a")!!.readingId)
            assertEquals(0,restored.importArchive(bytes).added)
            assertEquals(0,restored.observeDay(1,3000).first().summary.count.toInt())
            val deleted=StringBuilder();restored.export(1,3000,false,"UTC"){deleted.append(it)}
            assertTrue(HealthImports.archive(deleted.toString().toByteArray()).events.none {it.bpm!=null})
        } finally {other.close()}
    }
}
