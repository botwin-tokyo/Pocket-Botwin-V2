package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.adapter.companion.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ChatMediaLiveTest {
    @Test fun syntheticImageUpload() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mediaLive") == "true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val profile=app.root.settings.get(ConnectionId("companion-live-acceptance"))!!
        val image=android.graphics.Bitmap.createBitmap(16,16,android.graphics.Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.BLUE)
        val bytes=java.io.ByteArrayOutputStream().use {image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it);it.toByteArray()}
        image.recycle()
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {"%02x".format(it)}
        val media=CompanionMedia(profile,com.pocketbotwin.core.network.SafeHttpTransport(),app.root.secrets)
        try {
            repeat(2) { assertEquals(digest,(media.upload(CompanionImage("PocketBotwin synthetic image.png","image/png",bytes,digest)) as Outcome.Success).value) }
            assertArrayEquals(bytes,(media.download(digest) as Outcome.Success).value.bytes)
        } finally {bytes.fill(0)}
    }
    @Test fun syntheticImageRun() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("imageRunLive") == "true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val profile=app.root.settings.get(ConnectionId("companion-live-acceptance"))!!
        val bitmap=android.graphics.Bitmap.createBitmap(16,16,android.graphics.Bitmap.Config.ARGB_8888).apply {eraseColor(android.graphics.Color.BLUE)}
        val bytes=java.io.ByteArrayOutputStream().use {bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it);it.toByteArray()};bitmap.recycle()
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val gateway=CompanionGatewayAdapter(profile,com.pocketbotwin.core.network.SafeHttpTransport(),app.root.secrets,
            images=CompanionImageSource {Outcome.Success(CompanionImage("Synthetic blue square.png","image/png",bytes.copyOf(),digest))})
        val saved=android.util.AtomicFile(java.io.File(app.filesDir,"image-run-acceptance.json"))
        val json=com.pocketbotwin.core.contracts.ContractJson.format
        fun persist(run:RunRecord){val out=saved.startWrite();try{out.write(json.encodeToString(RunRecord.serializer(),run).toByteArray());saved.finishWrite(out)}catch(e:Exception){saved.failWrite(out);throw e}}
        var run=if(saved.baseFile.exists())json.decodeFromString(RunRecord.serializer(),saved.readFully().decodeToString()) else {
            val local=ConversationId("synthetic-image-acceptance")
            val request=RequestId(java.util.UUID.randomUUID().toString())
            val turn=SubmitTurn(request,local,profile.id,"Synthetic mobile image test. Describe the attached image in one short sentence. Do not use tools or change anything.",listOf(AttachmentId("synthetic-image")))
            val session=(gateway.prepareSession(turn,null) as Outcome.Success).value!!
            val pending=RunRecord(request,local,profile.id,request.value,"synthetic",RunState.SUBMITTING,sessionMapping=session,submissionAttempted=true)
            persist(pending)
            (gateway.submit(turn,pending) as Outcome.Success).value.also(::persist)
        }
        assertNotNull("Unconfirmed submission retained; do not resubmit",run.remoteRunId)
        kotlinx.coroutines.withTimeout(120_000){while(!run.state.isTerminal){kotlinx.coroutines.delay(1500);run=(gateway.reconcile(run) as Outcome.Success).value;persist(run)}}
        assertEquals(RunState.COMPLETED,run.state);assertTrue(run.partialText.isNotBlank())
        bytes.fill(0)
    }

    @Test fun conversationFilesListAndDownload()=runBlocking {
        val remote=InstrumentationRegistry.getArguments().getString("filesSession")
        assumeTrue(!remote.isNullOrBlank())
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val profile=app.root.settings.get(ConnectionId("companion-live-acceptance"))!!
        val api=CompanionFiles(profile,com.pocketbotwin.core.network.SafeHttpTransport(),app.root.secrets)
        val page=(api.list(remote!!) as Outcome.Success).value
        assertTrue(page.items.isNotEmpty())
        val file=page.items.first {it.mime=="image/png"}
        val bytes=(api.download(file) as Outcome.Success).value
        assertEquals(file.id,CompanionFiles.hash(bytes));assertNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size))
    }

}
