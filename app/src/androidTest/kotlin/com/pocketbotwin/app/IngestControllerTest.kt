package com.pocketbotwin.app

import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.UUID

class IngestControllerTest {
    private val app=ApplicationProvider.getApplicationContext<PocketApplication>()
    private val dir=File(app.cacheDir,"ingest-test-${UUID.randomUUID()}").apply {mkdirs()}
    private val context=object:ContextWrapper(app){override fun getFilesDir()=dir}
    private val profile=WhisperEndpoint.profile().copy(endpoint=EndpointIdentity("https://whisper.example","/v1"),secretRef=SecretRef("test"))
    private val settings=object:SpeechProfileRepository {
        val values=MutableStateFlow(listOf(profile))
        override fun observeProfiles()=values
        override suspend fun save(profile:SpeechProfile):WriteResult<SpeechProfile>{values.value=listOf(profile);return WriteResult.Saved(profile)}
        override suspend fun delete(id:SpeechProfileId)=WriteResult.Saved(Unit)
    }
    private val secrets=object:SecretStore {
        override suspend fun store(binding:CredentialBinding,material:SecretMaterial)=Outcome.Success(Unit)
        override suspend fun read(binding:CredentialBinding):Outcome<SecretMaterial> {
            assertEquals(WhisperEndpoint.PROTOCOL,binding.protocol)
            return Outcome.Success(SecretMaterial("synthetic".toByteArray()))
        }
        override suspend fun delete(ref:SecretRef)=Outcome.Success(Unit)
    }
    private fun controller(t:HttpTransport,duration:Long=1000)=IngestController(context,secrets,t,settings){_,mime->AudioFormat(mime) to duration}
    private suspend fun recording(c:IngestController) {
        c.recordingFile().writeBytes(ByteArray(24).also {"ftypM4A ".toByteArray().copyInto(it,4)})
        c.acceptRecording(c.recordingFile());assertNotNull(c.state.value.disk.sourceId)
    }
    @After fun cleanup(){dir.deleteRecursively()}
    @Test fun homeRecordingUsesWhisperAndReviewedTextSurvivesRestart()=runBlocking {
        var calls=0
        val transport=HttpTransport {
            calls++;assertEquals("https://whisper.example/v1/audio/transcriptions",it.url)
            assertEquals("Bearer synthetic",it.headers["Authorization"])
            val body=it.body!!.decodeToString()
            assertFalse(body.contains("name=\"language\""));assertFalse(body.contains("createJobs"))
            assertTrue(body.contains("whisper-small"))
            HttpResponse(200,mapOf("Content-Type" to listOf("application/json")),"{\"text\":\"Hello ??\",\"language_detection\":\"auto\"}".toByteArray())
        }
        val c=controller(transport);recording(c);c.begin(profile)
        assertEquals("Transcription: complete",c.state.value.disk.stage)
        assertEquals("Hello ??",c.state.value.disk.transcript)
        c.edit("Reviewed words")
        val restored=controller(transport);restored.checkStatus();restored.begin()
        assertEquals("Reviewed words",restored.state.value.disk.transcript);assertEquals(1,calls)
    }
    @Test fun failedRequestIsRetainedAndNeverAutomaticallyResent()=runBlocking {
        var sends=0
        val t=HttpTransport {sends++;throw java.io.IOException()}
        val c=controller(t);recording(c);c.begin()
        val restored=controller(t);restored.checkStatus()
        assertEquals(1,sends);assertNotNull(restored.state.value.disk.sourceId)
        assertEquals("Transcription: failed",restored.state.value.disk.stage)
    }
    @Test fun oldPendingJobsNeverContactOldEndpoint()=runBlocking {
        val state=File(dir,"voice-ingest/state.json").apply{parentFile!!.mkdirs()}
        state.writeText(Json.encodeToString(IngestDisk(connection=ScheduleConfiguration(EndpointIdentity("https://old.example"),SecretRef("old"),SecretRef("old")),jobId="legacy",transcript="Saved review",stage="Transcription: complete")))
        val c=controller(HttpTransport {error("Legacy backend must not be called")})
        c.checkStatus();assertEquals("Saved review",c.state.value.disk.transcript)
    }
    @Test fun changedSourceAndChangedProfileFailBeforeUpload()=runBlocking {
        var sends=0;val t=HttpTransport {sends++;error("No write")}
        val c=controller(t);recording(c)
        c.begin(profile.copy(endpoint=EndpointIdentity("https://other.example","/v1")))
        assertEquals(0,sends)
        File(dir,"voice-ingest/${c.state.value.disk.sourceId}.audio").writeBytes(byteArrayOf(4,5,6))
        c.begin();assertEquals(0,sends);assertNotNull(c.state.value.message)
    }
    @Test fun durationOverTwoMinutesIsRejectedBeforeUpload()=runBlocking {
        val c=controller(HttpTransport {error("Must not upload")},120001)
        c.recordingFile().writeBytes(ByteArray(24));c.acceptRecording(c.recordingFile())
        assertNull(c.state.value.disk.sourceId);assertNotNull(c.state.value.message)
    }
}
