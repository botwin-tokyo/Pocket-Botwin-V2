package com.pocketbotwin.app

import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class IngestLiveTest {
    @Test fun syntheticRecordedSpeechSurvivesRestart()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("ingestLive")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val dir=File(app.cacheDir,"ingest-live-acceptance").apply {mkdirs()}
        val context=object:ContextWrapper(app){override fun getFilesDir()=dir}
        var c=IngestController(context,app.root.secrets)
        if(c.state.value.disk.stage=="Transcription: complete")c.clear()
        if(c.state.value.disk.sourceId==null){assertTrue(File(app.filesDir,"synthetic-voice.m4a").length()>1000);File(app.filesDir,"synthetic-voice.m4a").copyTo(c.recordingFile(),overwrite=true);c.acceptRecording(c.recordingFile())}
        c.begin()
        assertEquals(c.state.value.message,"Transcription: complete",c.state.value.disk.stage)
        assertTrue(c.state.value.disk.transcript.contains("review",ignoreCase=true))
        c=IngestController(context,app.root.secrets)
        assertEquals("Transcription: complete",c.state.value.disk.stage)
        c.edit("Reviewed synthetic transcript")
        val restored=IngestController(context,app.root.secrets);restored.checkStatus()
        assertEquals("Reviewed synthetic transcript",restored.state.value.disk.transcript)
    }
}
