package com.pocketbotwin.adapter.companion

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CompanionFilesTest {
    private val profile=ConnectionProfile(ConnectionId("test"),"test",ConnectionMode.COMPANION,EndpointIdentity("https://example.test"),ModelConfig(CompanionGatewayAdapter.PROTOCOL),SecretRef("key"))
    private val secrets=object:SecretStore {
        override suspend fun read(binding:CredentialBinding)=Outcome.Success(SecretMaterial("synthetic-key".toByteArray()))
        override suspend fun store(binding:CredentialBinding,material:SecretMaterial)=Outcome.Success(Unit)
        override suspend fun delete(ref:SecretRef)=Outcome.Success(Unit)
    }
    private fun response(s:String)=HttpResponse(200,emptyMap(),s.toByteArray())
    @Test fun pagesRetainOpaqueContinuationAndIgnoreServerDownloadUrls()=runTest {
        val digest=CompanionFiles.hash("hello".toByteArray());var count=0
        val api=CompanionFiles(profile,HttpTransport {r->count++;assertEquals("https://example.test/api/sessions/thread/files",r.url)
            if(count==2)assertEquals("200",r.queryParameters["offset"])
            response("""{"items":[{"id":"$digest","name":"../notes.txt","mime":"text/plain","size":5,"url":"https://untrusted.invalid"}],"next":${if(count==1) "{\"offset\":200,\"messages_done\":false}" else "null"},"scanned":200,"unavailable":1}""")},secrets)
        val first=(api.list("thread") as Outcome.Success).value
        assertEquals("notes.txt",first.items.single().name);assertEquals(1,first.unavailable)
        assertNull((api.list("thread",first.next) as Outcome.Success).value.next)
    }
    @Test fun downloadedBytesMustMatchContentIdentity()=runTest {
        val bytes="hello".toByteArray();val id=CompanionFiles.hash(bytes);var calls=0
        val api=CompanionFiles(profile,HttpTransport {r->calls++
            if(r.url.endsWith("/info"))response("""{"id":"$id","name":"notes.txt","mime":"text/plain","size":5}""")
            else {assertEquals("https://example.test/api/media/$id",r.url);assertEquals("true",r.queryParameters["download"]);HttpResponse(200,emptyMap(),"wrong".toByteArray())}},secrets)
        assertTrue(api.download(CompanionFile(id,"notes.txt","text/plain",5)) is Outcome.Failure);assertEquals(2,calls)
    }
    @Test fun maliciousCursorNeverReachesNetwork()=runTest {
        val api=CompanionFiles(profile,HttpTransport {error("No network")},secrets)
        try {api.list("thread",mapOf("url" to "https://foreign.test"));fail()}catch(_:IllegalArgumentException){}
    }
}
