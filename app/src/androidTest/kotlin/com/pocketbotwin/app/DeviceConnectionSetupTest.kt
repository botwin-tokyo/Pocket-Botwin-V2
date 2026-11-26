package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Explicit local provisioning only; no remote record mutations or model requests. */
class DeviceConnectionSetupTest {
    @Test fun verifyInstalledConnections() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("deviceReadCheck") == "true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val root=app.root
        val profile=root.settings.get(ConnectionId("companion-live-acceptance"))!!
        assertTrue(root.connections.sharedHistory(profile)!!.list() is Outcome.Success)
        assertTrue(root.sharedContacts.refresh() is Outcome.Success)
        assertTrue(root.sharedNotes.refresh(SharedNoteFilter()) is Outcome.Success)
        val today=java.time.LocalDate.now().toString()
        assertTrue(root.schedule.loadWindow(today,today,java.time.ZoneId.systemDefault().id,false) is Outcome.Success)
        assertTrue(root.schedule.loadDay(today) is Outcome.Success)
        val voice=root.settings.observeProfiles().first().single {it.id.value=="voice-stt"}
        assertTrue(com.pocketbotwin.adapter.stt.whisper.WhisperProtocol.validate(voice)==null)
        val speech=ChatSpeechController(app,root.secrets)
        try {assertTrue(speech.configured())} finally {speech.close()}
    }

    @Test fun configureVoiceInput() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("deviceSetup") == "true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        // Whisper has its own credential; provision with WhisperDeviceTest, never the Calendar key.
        val voice=app.root.settings.observeProfiles().first().single {it.id.value=="voice-stt"}
        assertTrue(com.pocketbotwin.adapter.stt.whisper.WhisperProtocol.validate(voice)==null && voice.secretRef!=null)
    }

    @Test fun configureContacts() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("deviceSetup") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val fixture = File(app.filesDir, "device-setup-private.json")
        val config = try { Json.parseToJsonElement(fixture.readText()).jsonObject.getValue("v2").jsonObject } finally { fixture.delete() }
        assertTrue(app.root.sharedContacts.configure(config.getValue("baseUrl").jsonPrimitive.content, config.getValue("readBearer").jsonPrimitive.content) is Outcome.Success)
    }
    @Test fun playSyntheticKokoroResponse() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("kokoroLive") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val controller = ChatSpeechController(app, app.root.secrets)
        try {
            assertTrue(controller.configured())
            val id = java.util.UUID.randomUUID().toString()
            controller.speak(RunRecord(RequestId(id), ConversationId("speech-check"), ConnectionId("speech-check"), id, "synthetic",
                state = RunState.COMPLETED, partialText = "Voice replies are ready. You can turn them on or off in chat."))
        } finally { controller.close() }
    }
    @Test fun configureKokoro() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("deviceSetup") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val fixture = File(app.filesDir, "device-setup-private.json")
        val config = try { Json.parseToJsonElement(fixture.readText()).jsonObject.getValue("kokoro").jsonObject } finally { fixture.delete() }
        check(config.getValue("header").jsonPrimitive.content == "X-API-Key")
        val controller = ChatSpeechController(app, app.root.secrets)
        try {
            controller.configure(config.getValue("baseUrl").jsonPrimitive.content, config.getValue("apiKey").jsonPrimitive.content)
            assertTrue(controller.configured())
        } finally { controller.close() }
    }
    @Test fun configureProvidedConnections() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("deviceSetup") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val fixture = File(app.filesDir, "device-setup-private.json")
        val config = try { Json.parseToJsonElement(fixture.readText()).jsonObject } finally { fixture.delete() }
        val root = app.root
        val v2 = config.getValue("v2").jsonObject
        val companion = config.getValue("companion").jsonObject
        val profile = ConnectionProfile(ConnectionId("companion-live-acceptance"), "Agent companion", ConnectionMode.COMPANION,
            EndpointPolicy.validate(companion.getValue("baseUrl").jsonPrimitive.content).valueOrNull()!!,
            ModelConfig("agent-companion-v1"))
        val key = companion.getValue("appBearer").jsonPrimitive.content
        assertTrue("Companion verification failed", root.connections.test(profile, key) is Outcome.Success)
        assertTrue("Companion save failed", root.connections.save(profile, key) is Outcome.Success)
        val saved = root.settings.get(profile.id)!!
        assertTrue("Shared history read failed", root.connections.sharedHistory(saved)!!.list() is Outcome.Success)
        assertTrue("Calendar/To-do setup failed", root.schedule.configure(v2.getValue("baseUrl").jsonPrimitive.content,
            v2.getValue("readBearer").jsonPrimitive.content, "") is Outcome.Success)
        assertTrue("Notes setup failed", root.sharedNotes.useScheduleConnection(root.schedule.configuration()!!) is Outcome.Success)
        root.settings.finishOnboarding()
    }
}
