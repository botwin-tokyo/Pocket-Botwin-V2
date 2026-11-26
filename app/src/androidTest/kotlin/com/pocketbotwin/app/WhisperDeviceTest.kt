package com.pocketbotwin.app

import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class WhisperDeviceTest {
    @Test fun syntheticMeetingStreamsAndFlushes()=runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("whisperStream")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val profile=app.root.settings.observeProfiles().first().single { it.id.value=="voice-stt" }
        val wav=File(app.filesDir,"whisper-synthetic.wav").readBytes()
        val view=java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var offset=12
        while(String(wav,offset,4,Charsets.US_ASCII)!="data") { val size=view.getInt(offset+4); offset+=8+size+(size%2) }
        val pcm=wav.copyOfRange(offset+8,offset+8+view.getInt(offset+4))
        val directory=File(app.cacheDir,"meeting-stream-test-${UUID.randomUUID()}")
        val store=com.pocketbotwin.feature.meetings.DurableMeetingAudioStore(directory)
        val recording=store.create("synthetic-test",false)
        val first=CompletableDeferred<Unit>()
        var chunks=0
        val stream=app.root.speech.openStream(profile) { text -> store.appendLiveText(recording.id,text); chunks++;first.complete(Unit) }
        try {
            var cursor=0
            while(cursor<pcm.size) { val end=minOf(cursor+3200,pcm.size);stream.sendPcm(pcm.copyOfRange(cursor,end));cursor=end;delay(100) }
            withTimeout(20_000) { first.await() }
            assertTrue("A transcript must arrive before stop",chunks>0)
            stream.finish()
            store.completeStream(recording.id)
            val saved=com.pocketbotwin.feature.meetings.DurableMeetingAudioStore(directory).get(recording.id)!!
            assertTrue(saved.streamComplete)
            assertTrue("Expected synthetic speech in saved text",saved.liveText.contains("review",ignoreCase=true))
            assertTrue("Stop must flush the final partial chunk",chunks>=2)
        }finally{stream.close();pcm.fill(0);wav.fill(0);directory.deleteRecursively()}
    }

    @Test fun provisionOwnerWhisper()=runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("whisperSetup")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val file=File(app.filesDir,"whisper-setup-private.json")
        try {
            val config=Json.parseToJsonElement(file.readText()).jsonObject
            val key=config.getValue("api_key").jsonPrimitive.content
            val origin = requireNotNull(EndpointPolicy.validate(config.getValue("origin").jsonPrimitive.content).valueOrNull()).origin
            val health=SafeHttpTransport().execute(HttpRequest(origin+"/health",headers=mapOf(
                "Authorization" to "Bearer $key","User-Agent" to "PocketBotwin/1.0")))
            assertEquals(200,health.status)
            assertEquals(WhisperEndpoint.MODEL,Json.parseToJsonElement(health.text()).jsonObject["model"]!!.jsonPrimitive.content)
            val profiles=app.root.settings.observeProfiles().first()
            val ids=(profiles.filter {it.route==SpeechRoute.WHISPER_COMPATIBLE}.map {it.id}+SpeechProfileId("voice-stt")).distinct()
            for(id in ids) {
                val profile=WhisperEndpoint.profile(id).copy(endpoint=EndpointIdentity(origin, WhisperEndpoint.PATH),secretRef=SecretRef(UUID.randomUUID().toString()))
                assertTrue(app.root.speech.saveCredential(profile,key) is Outcome.Success)
            }
            val saved=app.root.settings.observeProfiles().first().filter {it.id in ids}
            assertEquals(ids.size,saved.size)
            assertTrue(saved.all {it.endpoint==EndpointIdentity(origin,WhisperEndpoint.PATH) && it.protocol==WhisperEndpoint.PROTOCOL && it.secretRef!=null && it.languageTag=="auto"})
        }finally{file.delete()}
    }

    @Test fun syntheticSpeechThroughVoiceAndHome()=runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("whisperLive")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val profile=app.root.settings.observeProfiles().first().single {it.id.value=="voice-stt"}
        requireNotNull(profile.endpoint)
        val bytes=File(app.filesDir,"whisper-synthetic.wav").readBytes()
        val metadata=requireNotNull(com.pocketbotwin.adapter.stt.whisper.WhisperProtocol.wavMetadata(bytes))
        val operation=ActionId(UUID.randomUUID().toString())
        val ref=app.root.speech.media.saveAudio(operation,bytes,metadata.first)
        val result=app.root.speech.transcription(profile)!!.start(SpeechInput(operation,profile.id,ref,metadata.first,bytes.size.toLong(),metadata.second,true))
        assertTrue(result.toString(),result is Outcome.Success)
        val transcript=(result as Outcome.Success).value
        assertTrue(transcript.text.contains("review",ignoreCase=true))
        assertEquals(profile.endpoint!!.origin,transcript.provenance.sourceId)
        assertNull(transcript.languageTag)
        val directory=File(app.cacheDir,"whisper-home-${UUID.randomUUID()}").apply{mkdirs()}
        val context=object:ContextWrapper(app){override fun getFilesDir()=directory}
        try {
            val id=UUID.randomUUID().toString()
            val dir=File(directory,"voice-ingest").apply{mkdirs()}
            File(dir,"$id.audio").writeBytes(bytes)
            val hash=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
            File(dir,"state.json").writeText(Json.encodeToString(IngestDisk(sourceId=id,name="Synthetic test",mime="audio/wav",size=bytes.size.toLong(),digest=hash,stage="Ready to upload")))
            val controller=IngestController(context,app.root.secrets)
            controller.begin(profile)
            assertEquals(controller.state.value.message,"Transcription: complete",controller.state.value.disk.stage)
            assertTrue(controller.state.value.disk.transcript.contains("review",ignoreCase=true))
            controller.edit("Reviewed synthetic text")
            val restored=IngestController(context,app.root.secrets)
            restored.checkStatus()
            assertEquals("Reviewed synthetic text",restored.state.value.disk.transcript)
        }finally{bytes.fill(0);directory.deleteRecursively()}
    }
}
