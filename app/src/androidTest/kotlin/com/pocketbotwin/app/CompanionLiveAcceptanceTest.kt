package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.adapter.companion.*
import com.pocketbotwin.core.contracts.SharedConversationRow
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.SafeHttpTransport
import com.pocketbotwin.feature.home.cacheShared
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Explicit manual opt-in only. Private fixture enters over stdin and is deleted before requests. */
@RunWith(AndroidJUnit4::class)
class CompanionLiveAcceptanceTest {
    @Test fun nativeKeystoreSharedHistoryAndSyntheticRun() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("companionLive") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val root = app.root
        val fixture = File(app.filesDir, "companion-acceptance-private.json")
        val config = try { Json.parseToJsonElement(fixture.readText()).jsonObject } finally { fixture.delete() }
        val profileId = ConnectionId("companion-live-acceptance")
        val old = root.settings.get(profileId)
        val profile = old ?: ConnectionProfile(profileId, "Agent companion", ConnectionMode.COMPANION,
            EndpointPolicy.validate(config["origin"]!!.jsonPrimitive.content).valueOrNull()!!, ModelConfig(CompanionGatewayAdapter.PROTOCOL))
        val key = config["key"]!!.jsonPrimitive.content
        assertTrue("Native bootstrap failed", root.connections.test(profile, key) is Outcome.Success)
        assertTrue("Keystore profile save failed", root.connections.save(profile, key) is Outcome.Success)
        root.settings.finishOnboarding()
        val saved = root.settings.get(profileId)!!
        val source = root.connections.sharedHistory(saved)!!
        assertTrue("Shared catalog read failed", source.list() is Outcome.Success)
        // Durable synthetic IDs: rerunning this test cannot silently start another model request.
        val checkpoint = File(app.filesDir, "companion-acceptance-state.json")
        val ids = if (checkpoint.exists()) Json.parseToJsonElement(checkpoint.readText()).jsonObject else {
            val c = root.home.createConversation("PocketBotwin acceptance (synthetic)")
            buildJsonObject { put("conversation", c.id.value); put("request", UUID.randomUUID().toString()) }.also { checkpoint.writeText(it.toString()) }
        }
        val local = ConversationId(ids["conversation"]!!.jsonPrimitive.content)
        val request = RequestId(ids["request"]!!.jsonPrimitive.content)
        val sessions = CompanionSessions(saved, SafeHttpTransport(), root.secrets)
        val existing = root.home.getSessionMapping(local, profileId)
        val prepared = sessions.ensure(local, existing, "PocketBotwin acceptance (synthetic)")
        assertTrue("Synthetic session setup failed", prepared is Outcome.Success)
        val mapping = (prepared as Outcome.Success).value
        if (existing == null) assertTrue(root.home.cacheShared(mapping, mapping.remoteSessionId, "PocketBotwin acceptance (synthetic)", false, emptyList(), null, false, 0, false) is WriteResult.Saved)
        val prompt = "This is a synthetic PocketBotwin mobile integration test. Do not call tools or modify files. Reply exactly: PocketBotwin companion connection verified."
        val result = root.connections.chatService.submit(SubmitTurn(request, local, profileId, prompt))
        assertTrue("Synthetic submission failed", result is Outcome.Success)
        val submitted = (result as Outcome.Success).value
        val completed = if (submitted.state.isTerminal) submitted else withTimeout(120_000) {
            root.connections.chatService.observe(request).first { it?.state?.isTerminal == true }!!
        }
        assertEquals(RunState.COMPLETED, completed.state)
        assertTrue("No assistant output", completed.partialText.isNotBlank())
        val refreshed = source.open(SharedConversationRow(mapping.remoteSessionId, "PocketBotwin acceptance (synthetic)", "mobile"))
        assertTrue("Authoritative history refresh failed", refreshed is Outcome.Success)
        val remoteHistory = sessions.history(mapping.remoteSessionId)
        assertTrue("Server transcript read failed", remoteHistory is Outcome.Success)
        assertEquals("Duplicate synthetic user message", 1, (remoteHistory as Outcome.Success).value.items.count { it.role == MessageRole.USER && it.text == prompt })
        assertTrue("Assistant output not yet in authoritative history", remoteHistory.value.items.any { it.role == MessageRole.ASSISTANT && it.text == completed.partialText })
        val messages = root.home.messages(local).first()
        assertEquals("Duplicate cached user message", 1, messages.count { it.role == MessageRole.USER && it.text == prompt })
        assertEquals("Duplicate cached assistant message", 1, messages.count { it.role == MessageRole.ASSISTANT && it.text == completed.partialText })
        root.home.setActive(local)
        val draft = root.home.getDraft(local)
        assertTrue(root.home.saveDraft(draft.copy(text = "Unsent acceptance restart draft"), draft.revision) is WriteResult.Saved)
        File(app.filesDir, "companion-acceptance-result.json").writeText(buildJsonObject {
            put("bootstrap", "passed"); put("keystore", "passed"); put("catalog", "passed"); put("synthetic_run", "completed"); put("authoritative_history", "passed"); put("duplicate_bubbles", false)
        }.toString())
        Unit
    }
    @Test fun restoreConfiguredConnectionAndCachedThread() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("companionRestore") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val root = app.root
        val ids = Json.parseToJsonElement(File(app.filesDir, "companion-acceptance-state.json").readText()).jsonObject
        val local = ConversationId(ids["conversation"]!!.jsonPrimitive.content)
        val profile = root.settings.get(ConnectionId("companion-live-acceptance"))!!
        assertFalse("Verification should not survive process restart", root.connections.canSend(profile.id))
        assertEquals(local, root.home.restoreOrCreate().id)
        assertEquals("Unsent acceptance restart draft", root.home.getDraft(local).text)
        assertFalse(File(app.filesDir, "companion-acceptance-private.json").exists())
        // Reverification reads the stored Keystore key; no private fixture and no new task.
        val source = root.connections.sharedHistory(profile)!!
        assertTrue("Keystore-backed restart refresh failed", source.refresh(local) is Outcome.Success)
        assertTrue(root.connections.canSend(profile.id))
        assertEquals("Unsent acceptance restart draft", root.home.getDraft(local).text)
        val result = File(app.filesDir, "companion-acceptance-result.json")
        val old = Json.parseToJsonElement(result.readText()).jsonObject
        result.writeText(JsonObject(old + ("process_restart" to JsonPrimitive("passed"))).toString())
        Unit
    }
}
