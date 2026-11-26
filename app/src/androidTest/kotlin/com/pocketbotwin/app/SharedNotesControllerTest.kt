package com.pocketbotwin.app

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SharedNotesControllerTest {
    private val root = ApplicationProvider.getApplicationContext<Context>()
    private val dir = File(root.cacheDir, "shared-notes-test-${UUID.randomUUID()}").apply { mkdirs() }
    private val context = object : ContextWrapper(root) { override fun getFilesDir() = dir }
    private val keys = mutableMapOf<SecretRef, ByteArray>()
    private val secrets = object : SecretStore {
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial): Outcome<Unit> { keys[binding.secretRef] = material.bytes.copyOf(); return Outcome.Success(Unit) }
        override suspend fun read(binding: CredentialBinding) = Outcome.Success(SecretMaterial(keys[binding.secretRef]!!.copyOf()))
        override suspend fun delete(ref: SecretRef): Outcome<Unit> { keys.remove(ref); return Outcome.Success(Unit) }
    }
    private fun note(revision: Int = 7, body: String = "Original") = """{"id":"note-1","revision":$revision,"title":"Title","body":"$body","category":null,"tags":[],"pinned":false,"archived":false,"trashed":false,"updatedAt":123}"""
    private fun response(value: String) = HttpResponse(200, emptyMap(), "{\"result\":$value}".toByteArray())
    private fun body(request: HttpRequest) = Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject
    private suspend fun configured(transport: HttpTransport) = SharedNotesController(context, secrets, transport).also { assertTrue(it.configure("https://example.test", "synthetic-key") is Outcome.Success) }
    @After fun cleanup() { dir.deleteRecursively() }
    @Test fun acknowledgedDraftSurvivesRestartAndOfflineListingWithoutReplacement() = runBlocking {
        var offline = false
        val t = HttpTransport { r -> if(offline) throw java.io.IOException() else when(body(r)["operation"]!!.jsonPrimitive.content) {
            "capabilities" -> response("""{"local":true}""")
            "listNotes" -> response("[${note()}]")
            else -> response(note())
        } }
        val c = configured(t); c.refresh(SharedNoteFilter()); c.open("note-1")
        c.edit(c.state.value.draft!!.values.copy(body = "Keep my draft")); assertTrue(c.checkpoint() is Outcome.Success)
        val restored = SharedNotesController(context, secrets, t)
        assertEquals("Keep my draft", restored.state.value.draft!!.values.body)
        assertEquals(7L, restored.state.value.draft!!.base!!.revision)
        offline = true; assertTrue(restored.refresh(SharedNoteFilter(query = "new")) is Outcome.Failure)
        assertEquals(1, restored.state.value.notes.size); assertEquals("", restored.state.value.filter.query)
        assertEquals("Keep my draft", restored.state.value.draft!!.values.body)
    }
    @Test fun staleRevisionDoesNotRebaseOrDiscardDraft() = runBlocking {
        val writes = mutableListOf<JsonObject>()
        val c = configured(HttpTransport { r -> val b = body(r); when(b["operation"]!!.jsonPrimitive.content) {
            "capabilities" -> response("""{"local":true}""")
            "getNote" -> response(note())
            else -> { writes += b; HttpResponse(409, emptyMap(), """{"error":{"code":"revision_conflict","current":{"revision":8}}}""".toByteArray()) }
        } })
        c.open("note-1"); c.edit(c.state.value.draft!!.values.copy(body = "Unsaved")); c.checkpoint()
        assertTrue(c.save() is Outcome.Failure)
        assertEquals(7L, writes.single()["payload"]!!.jsonObject["expectedRevision"]!!.jsonPrimitive.long)
        assertEquals("Unsaved", c.state.value.draft!!.values.body)
        assertEquals(NoteWriteState.REJECTED, c.state.value.pending!!.state)
        assertTrue(c.configure("https://other.test", "key") is Outcome.Unsupported)
        assertTrue(c.newDraft() is Outcome.Unsupported)
    }
    @Test fun uncertainCreateRetriesOriginalEnvelopeAndPreservesNewerDraftAcrossRestart() = runBlocking {
        var fail = true; val calls = mutableListOf<JsonObject>()
        val t = HttpTransport { r -> val b = body(r); when(b["operation"]!!.jsonPrimitive.content) {
            "capabilities" -> response("""{"local":true}""")
            "listNotes" -> response("[${note(1, "Sent text")}]")
            else -> { calls += b; if(fail) throw java.io.IOException(); response(note(1, "Sent text")) }
        } }
        val c = configured(t); c.newDraft(); c.edit(SharedNoteValues("Title", "Sent text")); c.checkpoint(); assertTrue(c.save() is Outcome.Failure)
        c.edit(SharedNoteValues("x".repeat(1001), "Newer draft")); c.checkpoint()
        val restored = SharedNotesController(context, secrets, t)
        assertEquals(NoteWriteState.UNCERTAIN, restored.state.value.pending!!.state)
        restored.refresh(SharedNoteFilter()); assertEquals(1, calls.size)
        assertTrue(restored.save() is Outcome.Unsupported)
        fail = false; assertTrue(restored.retryPending() is Outcome.Success)
        assertEquals(calls[0], calls[1]); assertEquals("note-1", restored.state.value.draft!!.base!!.id)
        assertEquals("Newer draft", restored.state.value.draft!!.values.body)
        assertEquals(1001, restored.state.value.draft!!.values.title.length)
        assertEquals(NoteWriteState.SUCCEEDED, restored.state.value.pending!!.state)
    }
    @Test fun confirmedSaveWithFailedRefreshCannotBeRetried() = runBlocking {
        val c = configured(HttpTransport { r -> when(body(r)["operation"]!!.jsonPrimitive.content) {
            "capabilities" -> response("""{"local":true}""")
            "listNotes" -> throw java.io.IOException()
            else -> response(note(1, "New"))
        } })
        c.newDraft(); c.edit(SharedNoteValues("Title", "New")); c.checkpoint()
        assertTrue(c.save() is Outcome.Success); assertEquals(NoteWriteState.SUCCEEDED, c.state.value.pending!!.state)
        assertTrue(c.retryPending() is Outcome.Unsupported); assertEquals("note-1", c.state.value.draft!!.base!!.id)
    }
    @Test fun corruptStorageIsNotOverwritten() = runBlocking {
        val file = File(dir, "shared-notes/state.json").apply { parentFile!!.mkdirs(); writeText("broken") }
        val c = SharedNotesController(context, secrets, HttpTransport { error("No network") })
        assertTrue(c.newDraft() is Outcome.Unsupported); assertEquals("broken", file.readText())
    }
    @Test fun deliveryFailureDoesNotMakeConfirmedNoteSaveUncertain() = runBlocking {
        val partialDelivery = note(1, "New").dropLast(1) + """, "backup":{"status":"partial","error":"private error"}}"""
        val c = configured(HttpTransport { r -> when(body(r)["operation"]!!.jsonPrimitive.content) {
            "capabilities" -> response("""{"local":true}""")
            "listNotes" -> response("[$partialDelivery]")
            else -> response(partialDelivery)
        } })
        c.newDraft(); c.edit(SharedNoteValues("Title", "New")); c.checkpoint()
        assertTrue(c.save() is Outcome.Success); assertEquals(NoteWriteState.SUCCEEDED, c.state.value.pending!!.state)
        assertTrue(c.state.value.draft!!.base!!.backup.hasError)
    }
}
