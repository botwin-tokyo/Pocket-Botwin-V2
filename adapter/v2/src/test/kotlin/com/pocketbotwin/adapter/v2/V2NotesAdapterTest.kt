package com.pocketbotwin.adapter.v2

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class V2NotesAdapterTest {
    private val endpoint = EndpointIdentity("https://example.test")
    private val bindings = mutableListOf<CredentialBinding>()
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> { bindings += binding; return Outcome.Success(SecretMaterial("synthetic".toByteArray())) }
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
    }
    private val noteJson = """{"id":"note-1","revision":7,"title":"Title","body":"Body","category":null,"tags":["tag"],"pinned":true,"archived":false,"trashed":false,"updatedAt":123,"backup":{"status":"pending","revision":7,"acknowledgedRevision":6,"error":"private"},"memory":{"status":"synced"}}"""
    private fun adapter(block: suspend (HttpRequest) -> HttpResponse) = V2NotesAdapter(V2ScheduleConnection(endpoint, SecretRef("read"), SecretRef("write")), HttpTransport(block), secrets)
    private fun response(result: String) = HttpResponse(200, emptyMap(), "{\"result\":$result}".toByteArray())
    @Test fun arraysAndCanonicalNotesDecodeWithScopedReadKey() = runTest {
        val a = adapter { request -> assertEquals("https://example.test/v1/notes/dispatch", request.url); response("[$noteJson]") }
        val result = a.list(SharedNoteFilter()) as Outcome.Success
        val note = result.value.single()
        assertEquals(7L, note.revision); assertTrue(note.pinned); assertTrue(note.backup.hasError); assertEquals(6L, note.backup.acknowledgedRevision)
        assertEquals(V2NotesAdapter.PROTOCOL, bindings.single().protocol); assertEquals("read", bindings.single().secretRef.value)
    }
    @Test fun updatesPreserveBaseRevisionAndFullValuesWithExactKey() = runTest {
        val note = V2NotesAdapter.parseNote(Json.parseToJsonElement(noteJson).jsonObject)
        val values = note.values.copy(body = "Unsaved draft")
        val payload = V2NotesAdapter.save(values, note)
        val requests = mutableListOf<HttpRequest>(); val a = adapter { requests += it; response(noteJson) }
        repeat(2) { a.dispatch("updateNote", payload, "note-persistent-key-0001") }
        assertArrayEquals(requests[0].body, requests[1].body)
        assertEquals(7L, payload["expectedRevision"]!!.jsonPrimitive.long)
        assertEquals("Unsaved draft", payload["values"]!!.jsonObject["body"]!!.jsonPrimitive.content)
        assertEquals("write", bindings.last().secretRef.value)
        assertEquals(7L, V2NotesAdapter.change(note, false)["expectedRevision"]!!.jsonPrimitive.long)
    }
    @Test fun boundedValuesIdentityAndMissingRecordFailWithoutReplacement() = runTest {
        assertThrows(IllegalArgumentException::class.java) { V2NotesAdapter.identity("../other") }
        assertThrows(IllegalArgumentException::class.java) { V2NotesAdapter.save(SharedNoteValues(tags = listOf(""))) }
        assertThrows(IllegalArgumentException::class.java) { V2NotesAdapter.filterPayload(SharedNoteFilter(collection = "unsupported")) }
        assertTrue(adapter { response(noteJson.replace("note-1", "other")) }.get("note-1") is Outcome.Failure)
    }
    @Test fun failedWriteIsNotReplayedAndServerTextIsRedacted() = runTest {
        var calls = 0
        val result = adapter { calls++; throw java.io.IOException("private") }.dispatch("createNote", V2NotesAdapter.save(SharedNoteValues()), "note-persistent-key-0001") as Outcome.Failure
        assertEquals(1, calls); assertFalse(result.error.userMessage.contains("private"))
    }
    @Test fun standaloneAlarmArrayIsReadOnly() = runTest {
        val a = V2ScheduleAdapter(V2ScheduleConnection(endpoint, SecretRef("read")), HttpTransport { response("""[{"id":"alarm","name":"Standalone","scopeType":"standalone","scheduleMode":"relative"}]""") }, secrets)
        val alarm = (a.standaloneAlarms() as Outcome.Success).value.single()
        assertFalse(alarm.removable); assertNull(alarm.input)
    }
}
