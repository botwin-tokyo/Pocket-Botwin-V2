package com.pocketbotwin.feature.capture

import android.content.Context
import android.content.ContextWrapper
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.capture.data.*
import com.pocketbotwin.feature.capture.domain.CaptureDraft
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CaptureCleanupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "cleanup-${UUID.randomUUID()}.db"
    private val directory = File(context.filesDir, "cleanup-${UUID.randomUUID()}").apply { mkdirs() }
    private val isolated = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = directory
    }
    private var database = openDatabase()
    private fun openDatabase() = Room.databaseBuilder(context, CaptureDatabase::class.java, name).build()
    private fun store() = CaptureLocalStore(isolated, database)
    private val now = System.currentTimeMillis()
    private fun file(extension: String = "bin", recent: Boolean = false): Pair<AttachmentId, File> {
        val id = AttachmentId(UUID.randomUUID().toString())
        val file = File(directory, "capture_sources/${id.value}.$extension")
        file.parentFile!!.mkdirs(); file.writeText("private capture")
        check(file.setLastModified(if (recent) now else now - 120_000))
        return id to file
    }
    private fun attachment(pair: Pair<AttachmentId, File>) = Attachment(pair.first, "Selected text", "text/plain", pair.second.length(), pair.second.toURI().toString())
    @After fun close() { database.close(); context.deleteDatabase(name); directory.deleteRecursively() }

    @Test fun reopenedStoreKeepsEveryLiveSourceAndRecentImports() = runBlocking {
        val home = file(); val review = file(); val unsaved = file(); val recent = file(recent = true)
        val orphan = file(); val partial = file("partial")
        val unknown = File(orphan.second.parentFile, "unmanaged.bin").apply { writeText("keep") }
        store().save(CaptureDraft("review", attachment = attachment(review)))
        database.close(); database = openDatabase()
        val result = store().cleanupUnreferenced({ setOf(home.first) }, setOf(unsaved.first), now)
        assertEquals(2, result.filesDeleted)
        assertEquals(30L, result.bytesReclaimed)
        listOf(home, review, unsaved, recent).forEach { assertTrue(it.second.exists()) }
        assertTrue(unknown.exists()); assertFalse(orphan.second.exists()); assertFalse(partial.second.exists())
    }
    @Test fun unreadableHomeSnapshotDeletesNothing() = runBlocking {
        val orphan = file()
        assertTrue(runCatching { store().cleanupUnreferenced({ error("Home unavailable") }, emptySet(), now) }.isFailure)
        assertTrue(orphan.second.exists())
    }
    @Test fun corruptReviewDeletesNothing() = runBlocking {
        val orphan = file()
        database.operations().put(CaptureOperationEntity(payload = "broken", revision = 1, updatedAt = now))
        assertTrue(runCatching { store().cleanupUnreferenced({ emptySet() }, emptySet(), now) }.isFailure)
        assertTrue(orphan.second.exists())
    }
    @Test fun invalidReviewDeletesNothing() = runBlocking {
        val orphan = file()
        database.operations().put(CaptureOperationEntity(payload = """{"operationId":""}""", revision = 1, updatedAt = now))
        assertTrue(runCatching { store().cleanupUnreferenced({ emptySet() }, emptySet(), now) }.isFailure)
        assertTrue(orphan.second.exists())
    }
    @Test fun reviewCommitWaitsForCleanupAcrossStoreInstances() = runBlocking {
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val cleanup = async(Dispatchers.Default) { store().cleanupUnreferenced({ entered.complete(Unit); release.await(); emptySet() }, emptySet(), now) }
        entered.await()
        val attempted = CompletableDeferred<Unit>()
        val saved = async(Dispatchers.Default) { attempted.complete(Unit); store().save(CaptureDraft("next")) }
        attempted.await()
        try { assertNull(withTimeoutOrNull(100) { saved.await(); true }) }
        finally { release.complete(Unit) }
        cleanup.await(); saved.await()
        assertEquals("next", store().restore()!!.operationId)
    }
    @Test fun cleanupReclaimsQuotaAndAllowsAnotherImport() = runBlocking {
        val orphan = file()
        RandomAccessFile(orphan.second, "rw").use { it.setLength(181L * 1024 * 1024) }
        check(orphan.second.setLastModified(now - 120_000))
        val source = File(context.cacheDir, "capture_camera/${UUID.randomUUID()}.txt")
        source.parentFile!!.mkdirs(); source.writeText("Import after cleanup")
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.capture.files", source)
            assertTrue(runCatching { store().import(uri) }.isFailure)
            assertEquals(181L * 1024 * 1024, store().cleanupUnreferenced({ emptySet() }, emptySet(), now).bytesReclaimed)
            val imported = store().import(uri)
            assertEquals("Import after cleanup", store().plainText(imported))
        } finally { source.delete() }
    }
}
