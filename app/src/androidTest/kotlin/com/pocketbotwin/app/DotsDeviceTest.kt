package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Explicitly selected-device setup and synthetic chat only. No keys in test assets. */
class DotsDeviceTest {
    @Test fun configure()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("dotsSetup")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>();val root=app.root
        val file=File(app.filesDir,"dots-setup-private.json")
        val config=try {Json.parseToJsonElement(file.readText()).jsonObject}finally {file.delete()}
        val id=ConnectionId("agent-dots")
        val profile=ConnectionProfile(id,"Agent Dots",ConnectionMode.DOTS,
            EndpointPolicy.validate(config.getValue("baseUrl").jsonPrimitive.content,config.getValue("dotId").jsonPrimitive.content).valueOrNull()!!,
            ModelConfig(DotsGateway.PROTOCOL),revision=root.settings.get(id)?.revision ?: 0)
        val key=config.getValue("apiKey").jsonPrimitive.content
        val previous=root.settings.observeActiveConnection().first()
        assertTrue("Dots verification failed",root.connections.test(profile,key) is Outcome.Success)
        assertTrue("Dots save failed",root.connections.save(profile,key) is Outcome.Success)
        root.settings.selectConnection(previous)
    }
    @Test fun liveSyntheticTurn()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("dotsLive")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>();val root=app.root
        val profile=root.settings.get(ConnectionId("agent-dots"))!!
        assertTrue(root.connections.test(profile,"") is Outcome.Success)
        val record=File(app.filesDir,"dots-acceptance.json")
        // Re-running this check resumes the original test; it never duplicates an uncertain send.
        val request=if(record.exists())RequestId(Json.parseToJsonElement(record.readText()).jsonObject.getValue("requestId").jsonPrimitive.content) else {
            check(root.home.activeRun()==null){"An existing chat run needs attention first"}
            val conversation=root.home.createConversation("Dots phone connection test")
            val id=RequestId(UUID.randomUUID().toString())
            record.writeText(buildJsonObject {put("requestId",id.value);put("conversationId",conversation.id.value)}.toString())
            val result=root.connections.chatService.submit(SubmitTurn(id,conversation.id,profile.id,"Reply with exactly POCKET_DOTS_PHONE_OK. Do not use tools."))
            assertTrue("Synthetic send did not return a durable run",result is Outcome.Success)
            id
        }
        val finished=withTimeout(240_000) {root.connections.chatService.observe(request).first {it!=null && (it.state.isTerminal || it.state==RunState.UNKNOWN_OUTCOME || it.state==RunState.AWAITING_APPROVAL)}}!!
        assertEquals("Dots run did not complete",RunState.COMPLETED,finished.state)
        assertTrue("Synthetic reply did not match",finished.partialText.contains("POCKET_DOTS_PHONE_OK"))
        assertNotNull(finished.remoteRunId)
        assertEquals(profile.id,finished.sessionMapping!!.connectionId)
        root.home.setActive(finished.conversationId)
        root.settings.savePreferences(root.settings.observePreferences().first().copy(homeChatTarget=HomeChatTarget.AGENT_DOTS))
        Unit
    }
    @Test fun verifyRestart()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("dotsRestart")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>();val root=app.root
        val record=Json.parseToJsonElement(File(app.filesDir,"dots-acceptance.json").readText()).jsonObject
        val run=root.home.getRun(RequestId(record.getValue("requestId").jsonPrimitive.content))!!
        assertEquals(RunState.COMPLETED,run.state)
        assertTrue(run.partialText.contains("POCKET_DOTS_PHONE_OK"))
        assertEquals(run.sessionMapping,root.home.getSessionMapping(run.conversationId,run.originConnectionId))
        assertTrue(root.connections.test(root.settings.get(run.originConnectionId)!!,"") is Outcome.Success)
        val profiles=root.settings.observeConnections().first()
        assertEquals(run.originConnectionId,resolveHomeChatProfile(HomeChatTarget.AGENT_DOTS,profiles,null)!!.id)
        assertNotNull(resolveHomeChatProfile(HomeChatTarget.CHAT_SERVER,profiles,null))
    }
}
