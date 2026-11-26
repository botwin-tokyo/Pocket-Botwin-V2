package com.pocketbotwin.adapter.morningwire

import com.pocketbotwin.core.network.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MorningWireClientTest {
    private val fixture="""{"schemaVersion":"1.0.0","editionId":"e","editionDate":"2026-10-23","status":"published","leadStoryId":"w","articles":[{"id":"n","slug":"story","headline":"Test story","content":"Full text\n\nSecond paragraph","category":"science","originalUrl":"https://example.org/story"},{"id":"w","slug":"weather","headline":"Forecast","content":"Forecast body","category":"weather"}],"sections":[{"id":"weather","label":"Weather","articleIds":["w"]},{"id":"science","label":"Science","articleIds":["n","missing"]}]}"""
    @Test fun completeBodiesAndFilteredReferences() {
        val d=MorningWireCodec.edition(fixture);assertEquals(1,d.articles.size);assertEquals("n",d.leadStoryId)
        assertEquals(listOf("n"),d.sections.single().articleIds);assertTrue(d.articles.single().content.contains("Second paragraph"))
    }
    @Test fun invalidPublicationAndBodiesAreRejected() {
        listOf(fixture.replace("published","draft"),fixture.replace("1.0.0","2.0.0"),fixture.replace("Full text\\n\\nSecond paragraph",""),fixture.replace("2026-10-23","2026-99-99")).forEach {assertTrue(runCatching {MorningWireCodec.edition(it)}.isFailure)}
    }
    @Test fun blankAddressNeverReachesTransport()=runBlocking {
        var requests = 0
        val client = MorningWireClient("", HttpTransport { requests++; error("Unexpected request") })
        assertTrue(runCatching { client.latest() }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, requests)
    }
    @Test fun requestsAreBoundedAndNotRetried()=runBlocking {
        var count=0
        val client=MorningWireClient("https://news.example",HttpTransport {r->count++;assertEquals("GET",r.method);assertTrue(r.url.startsWith("https://news.example/api/"));assertEquals(20*1024*1024,r.maxResponseBytes);HttpResponse(429,mapOf("Retry-After" to listOf("900")),byteArrayOf())},{1000L})
        val error=runCatching {client.latest()}.exceptionOrNull() as NewsRemoteFailure
        assertEquals(901000L,error.retryAt);assertEquals(1,count)
    }
    @Test fun conditionalResponseAndStableStoryIdentity()=runBlocking {
        val client=MorningWireClient("https://news.example",HttpTransport {r->assertEquals("tag",r.headers["If-None-Match"]);assertTrue(r.allowNotModified);HttpResponse(304,emptyMap(),byteArrayOf())})
        assertTrue(client.latest("tag").notModified)
        val a=MorningWireCodec.edition(fixture).articles.single()
        assertEquals(a.storyKey,a.copy(id="reordered",originalUrl="https://EXAMPLE.org/story#anchor").storyKey)
        assertFalse(safeNewsUrl("javascript:alert(1)"))
    }
    @Test fun retainedProductionFixtureWhenSupplied() {
        val path=System.getenv("NEWS_FIXTURE_PATH") ?: return
        val d=MorningWireCodec.edition(java.io.File(path).readText())
        assertTrue(d.articles.isNotEmpty());assertTrue(d.articles.all {it.content.isNotBlank()})
    }
}
