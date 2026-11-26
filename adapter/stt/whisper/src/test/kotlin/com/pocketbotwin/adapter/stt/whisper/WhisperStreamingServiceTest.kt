package com.pocketbotwin.adapter.stt.whisper
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import okhttp3.*
import okio.ByteString
import org.junit.Assert.*
import org.junit.Test

class WhisperStreamingServiceTest {
    private val profile = WhisperEndpoint.profile().copy(endpoint=EndpointIdentity("https://whisper.example","/v1"),secretRef=SecretRef("test-stream"))
    private val secrets = object: SecretStore {
        override suspend fun store(binding:CredentialBinding, material:SecretMaterial)=Outcome.Success(Unit)
        override suspend fun read(binding:CredentialBinding)=Outcome.Success(SecretMaterial("synthetic-key".toByteArray()))
        override suspend fun delete(ref:SecretRef)=Outcome.Success(Unit)
    }
    private class SocketFactory(val autoReady:Boolean=true):WebSocket.Factory {
        lateinit var listener:WebSocketListener
        lateinit var request:Request
        val connected=CompletableDeferred<Unit>()
        val binary=mutableListOf<ByteString>()
        val text=mutableListOf<String>()
        var count=0
        val socket=object:WebSocket {
            override fun request()=request
            override fun queueSize()=0L
            override fun send(bytes:ByteString):Boolean { binary.add(bytes);return true }
            override fun send(value:String):Boolean {
                text.add(value)
                if(value.contains("start") && autoReady) event("{\"type\":\"ready\"}")
                if(value.contains("stop")) { chunk("last");event("{\"type\":\"done\",\"chunks\":$count}") }
                return true
            }
            override fun close(code:Int,reason:String?):Boolean { event("{\"type\":\"closed\",\"code\":1000}");return true }
            override fun cancel() {}
        }
        override fun newWebSocket(request:Request,listener:WebSocketListener):WebSocket {
            this.request=request;this.listener=listener
            listener.onOpen(socket,Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(101).message("Switching protocols").build())
            connected.complete(Unit)
            return socket
        }
        fun event(text:String):Unit=listener.onMessage(socket,text)
        fun chunk(text:String) { event("{\"type\":\"transcript\",\"sequence\":${count++},\"final\":true,\"text\":\"$text\"}") }
    }
    @Test fun waitsForReadyStreamsBinaryAndPersistsFinalBeforeFinish()=runBlocking {
        val factory=SocketFactory(false)
        val received=mutableListOf<String>()
        val pending=async { WhisperStreamingService(secrets,factory).open(profile) { delay(20);received.add(it) } }
        factory.connected.await()
        assertFalse(pending.isCompleted)
        assertTrue(factory.request.url.toString().endsWith("/v1/audio/stream"))
        assertNull(factory.request.url.query)
        assertTrue(factory.text.single().contains("synthetic-key"))
        factory.event("{\"type\":\"ready\"}")
        val session=pending.await()
        try {
            val pcm=byteArrayOf(1,2,3,4)
            session.sendPcm(pcm)
            assertArrayEquals(pcm,factory.binary.single().toByteArray())
            factory.chunk("first")
            session.finish()
            assertEquals(listOf("first","last"),received)
        }finally{session.close()}
        assertFalse(WhisperAccelerator.mutex.isLocked)
    }
    @Test fun droppedConnectionFailsAndReleasesAccelerator()=runBlocking {
        val factory=SocketFactory()
        val session=WhisperStreamingService(secrets,factory).open(profile) {}
        factory.listener.onFailure(factory.socket,java.io.IOException("offline"),null)
        try {
            try { session.sendPcm(byteArrayOf(0,0));fail("Disconnected send succeeded") } catch(_:IllegalStateException) {}
            try { session.finish();fail("Disconnected finish succeeded") } catch(_:IllegalStateException) {}
        }finally{session.close()}
        assertFalse(WhisperAccelerator.mutex.isLocked)
    }
    @Test fun rejectsConcurrentUseAndOddPcmFrames()=runBlocking {
        val session=WhisperStreamingService(secrets,SocketFactory()).open(profile) {}
        try {
            try { WhisperStreamingService(secrets,SocketFactory()).open(profile) {};fail("Parallel stream accepted") } catch(_:IllegalStateException) {}
            try { session.sendPcm(byteArrayOf(0));fail("Odd PCM accepted") } catch(_:IllegalArgumentException) {}
        }finally{session.close()}
    }
}
