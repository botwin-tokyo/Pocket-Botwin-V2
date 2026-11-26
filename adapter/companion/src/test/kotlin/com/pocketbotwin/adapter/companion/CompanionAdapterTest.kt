package com.pocketbotwin.adapter.companion

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CompanionAdapterTest {
    private val profile = ConnectionProfile(ConnectionId("c"), "Test", ConnectionMode.COMPANION, EndpointIdentity("https://example.test"), ModelConfig(CompanionGatewayAdapter.PROTOCOL), SecretRef("s"))
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> {
            assertEquals(CredentialBinding(profile.secretRef!!, CompanionGatewayAdapter.PROTOCOL, profile.endpointIdentity), binding)
            return Outcome.Success(SecretMaterial("synthetic-test-key".toByteArray()))
        }
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial): Outcome<Unit> = error("No write")
        override suspend fun delete(ref: SecretRef): Outcome<Unit> = error("No delete")
    }
    private fun response(body: String, status: Int = 200) = HttpResponse(status, emptyMap(), body.toByteArray())
    private val local = ConversationId("local")
    private val request = RequestId("f9cdc738-bd54-4efb-943b-1d4a17bd5bc0")
    private fun pending(g: CompanionGatewayAdapter) = RunRecord(request, local, profile.id, "durable-key", "digest", RunState.SUBMITTING, sessionMapping = g.sessions.mapping(local, "mobile-server"), submissionAttempted = true)
    private fun row(state: String = "running", output: String = "Hello", updated: Int = 10, session: String = "mobile-server") = buildJsonObject {
        put("id", "companion-receipt"); put("upstream_id", "different-hermes-run"); put("session_id", session)
        put("state", state); put("output", output); put("updated", updated); put("approval", JsonNull)
    }
    @Test fun `submission uses UUID prompt and exact session with scoped bearer and explicit user agent`() = runTest {
        val calls = mutableListOf<HttpRequest>()
        val g = CompanionGatewayAdapter(profile, HttpTransport { calls += it; response(row().toString(), 202) }, secrets)
        val result = g.submit(SubmitTurn(request, local, profile.id, "Hello"), pending(g)) as Outcome.Success
        assertEquals("companion-receipt", result.value.remoteRunId!!.value)
        val call = calls.single(); assertEquals("https://example.test/api/runs", call.url)
        assertEquals("Bearer synthetic-test-key", call.headers["Authorization"])
        assertEquals("PocketBotwin/0.1 Android", call.headers["User-Agent"])
        assertEquals(buildJsonObject { put("request_id", request.value); put("session_id", "mobile-server"); put("prompt", "Hello") }, Json.parseToJsonElement(call.body!!.decodeToString()))
        assertFalse(call.toString().contains("synthetic-test-key"))
    }
    @Test fun `lost create acknowledgement reuses deterministic UUID and accepts returned server ID`() = runTest {
        val bodies = mutableListOf<String>()
        val sessions = CompanionSessions(profile, HttpTransport { bodies += it.body!!.decodeToString(); response("""{"id":"mobile-returned"}""", 201) }, secrets)
        repeat(2) { assertEquals("mobile-returned", (sessions.ensure(local, null) as Outcome.Success).value.remoteSessionId) }
        assertEquals(bodies[0], bodies[1]); java.util.UUID.fromString(Json.parseToJsonElement(bodies[0]).jsonObject.string("id"))
    }
    @Test fun `compaction blocks send until successor mapping is checkpointed`() = runTest {
        val sessions = CompanionSessions(profile, HttpTransport { assertEquals("GET", it.method); response("""{"session_id":"successor","items":[],"runs":[],"offset":0,"has_more":false}""") }, secrets)
        assertTrue(sessions.ensure(local, sessions.mapping(local, "old")) is Outcome.Unsupported)
    }
    @Test fun `snapshots replace unicode output and reject stale updates`() {
        val g = CompanionGatewayAdapter(profile, HttpTransport { error("No network") }, secrets, now = { 20_000 })
        val first = g.snapshot(pending(g), row(output = "A😀"))
        val next = g.snapshot(first, row(output = "A😀B", updated = 11))
        assertEquals("A😀B", next.partialText)
        assertEquals(next, g.snapshot(next, row(output = "A", updated = 9)))
        assertEquals(RunState.UNKNOWN_OUTCOME, g.snapshot(next, row(state = "unknown", updated = 12)).state)
    }
    @Test fun `foreign run or session cannot replace a saved identity`() {
        val g = CompanionGatewayAdapter(profile, HttpTransport { error("No network") }, secrets)
        assertThrows(IllegalArgumentException::class.java) { g.snapshot(pending(g), row(session = "foreign")) }
        assertThrows(IllegalArgumentException::class.java) { g.snapshot(pending(g).copy(remoteRunId = RunId("another")), row()) }
    }
    @Test fun `unknown delivery never posts during recovery`() = runTest {
        val g = CompanionGatewayAdapter(profile, HttpTransport { error("Recovery must not submit") }, secrets)
        assertEquals(RunState.UNKNOWN_OUTCOME, (g.reconcile(pending(g)) as Outcome.Success).value.state)
    }
    @Test fun `stop targets companion receipt and sends JSON object`() = runTest {
        val g = CompanionGatewayAdapter(profile, HttpTransport { assertEquals("https://example.test/api/runs/companion-receipt/stop", it.url); assertEquals("{}", it.body!!.decodeToString()); response("{}") }, secrets)
        assertTrue(g.requestStop(pending(g).copy(remoteRunId = RunId("companion-receipt"))) is Outcome.Success)
    }
    @Test fun `history retains raw page offset when tool rows are filtered`() = runTest {
        val s = CompanionSessions(profile, HttpTransport { response("""{"session_id":"resolved","offset":0,"has_more":true,"runs":[],"items":[{"id":"1","role":"tool","content":"private"},{"id":"2","role":"assistant","content":"Answer","timestamp":5.5}]}""") }, secrets)
        val page = (s.history("old") as Outcome.Success).value
        assertEquals(2, page.nextOffset); assertEquals("resolved", page.sessionId); assertEquals(1, page.items.size); assertEquals(5500L, page.items.single().timestamp)
    }
    @Test fun `auth errors do not reflect server bodies or credentials`() = runTest {
        val g = CompanionGatewayAdapter(profile, HttpTransport { response("sensitive server body", 401) }, secrets)
        val result = g.probe(profile) as Outcome.Failure
        assertEquals("AUTH_REJECTED", result.error.code); assertFalse(result.error.userMessage.contains("sensitive"))
    }
    @Test fun `scheduled deliveries cannot become a model session`() = runTest {
        val s = CompanionSessions(profile, HttpTransport { error("No network") }, secrets)
        assertTrue(s.ensure(local, s.mapping(local, "agent-scheduled")) is Outcome.Unsupported)
    }
    @Test fun `image only turn uploads before submission and uses content ids`() = runTest {
        val bytes = byteArrayOf(1,2,3)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val calls = mutableListOf<HttpRequest>()
        val g = CompanionGatewayAdapter(profile, HttpTransport {
            calls += it
            when {
                it.url.endsWith("/api/media") -> response("""{"id":"$digest","mime":"image/png","size":3}""",201)
                it.url.endsWith("/messages?offset=0&limit=1") || it.url.contains("/messages") -> response("""{"session_id":"mobile-server","items":[],"runs":[],"offset":0,"has_more":false}""")
                else -> response(row().toString(),202)
            }
        }, secrets, images = CompanionImageSource { Outcome.Success(CompanionImage("test.png","image/png",bytes.copyOf(),digest)) })
        val turn = SubmitTurn(request,local,profile.id,"",listOf(AttachmentId("a")))
        assertTrue(g.prepareSession(turn,pending(g).sessionMapping) is Outcome.Success)
        assertTrue(g.submit(turn,pending(g)) is Outcome.Success)
        assertEquals(3,calls.size)
        val body=Json.parseToJsonElement(calls.last().body!!.decodeToString()).jsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive(digest))),body["attachments"])
        assertTrue(g.submit(turn,pending(g)) is Outcome.Unsupported)
        assertEquals(3,calls.size)
    }
    @Test fun `changed image bytes never upload or submit`() = runTest {
        val g=CompanionGatewayAdapter(profile,HttpTransport { error("No network for invalid content") },secrets,
            images=CompanionImageSource {Outcome.Success(CompanionImage("test.png","image/png",byteArrayOf(1),"0".repeat(64)))})
        val turn=SubmitTurn(request,local,profile.id,"Image",listOf(AttachmentId("a")))
        assertTrue(g.prepareSession(turn,null) is Outcome.Unsupported)
        assertTrue(g.submit(turn,pending(g)) is Outcome.Unsupported)
    }
    @Test fun `upload acknowledgement must match original bytes`() = runTest {
        val bytes=byteArrayOf(1)
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {"%02x".format(it)}
        val media=CompanionMedia(profile,HttpTransport {response("""{"id":"${"0".repeat(64)}","mime":"image/png","size":1}""",201)},secrets)
        assertTrue(media.upload(CompanionImage("x","image/png",bytes,digest)) is Outcome.Failure)
    }

    @Test fun `tool status uses authoritative snapshots and cannot execute actions`() {
        val g=CompanionGatewayAdapter(profile,HttpTransport {error("No effects")},secrets)
        val active=g.snapshot(pending(g),JsonObject(row()+mapOf("activity" to JsonPrimitive("Searching notes"),"activity_at" to JsonPrimitive(9))))
        assertEquals("Searching notes",active.activity)
        assertEquals(9000L,active.activityAtEpochMillis)
        assertEquals(active,g.snapshot(active,row(updated=8)))
        val done=g.snapshot(active,row(state="completed",updated=11))
        assertNull(done.activity)
        assertEquals(RunState.COMPLETED,done.state)
    }

    @Test fun `shared images accept only fixed media paths and preserve other markdown`() = runTest {
        val digest="a".repeat(64)
        val text="Picture\n\n![Uploaded image](/api/media/$digest)"
        val body=buildJsonObject {put("session_id","resolved");put("offset",0);put("has_more",false);put("items",buildJsonArray {
            add(buildJsonObject {put("id","image");put("role","user");put("content",text)})
            add(buildJsonObject {put("id","foreign");put("role","assistant");put("content","![x](https://foreign.test/api/media/$digest)")})
        })}
        val sessions=CompanionSessions(profile,HttpTransport {response(body.toString())},secrets)
        val rows=(sessions.history("resolved") as Outcome.Success).value.items
        assertEquals("Picture",rows[0].text);assertEquals(listOf(digest),rows[0].imageIds)
        assertTrue(rows[1].imageIds.isEmpty());assertTrue(rows[1].text.contains("https://foreign.test"))
    }

}
