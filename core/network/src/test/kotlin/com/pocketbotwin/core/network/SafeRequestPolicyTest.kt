package com.pocketbotwin.core.network
import org.junit.Assert.*
import org.junit.Test
class SafeRequestPolicyTest {
    @Test fun `attachment download and continuation query keys reach transport`() {
        val query=linkedMapOf("download" to "true","deliveries_offset" to "20","sources_offset" to "2","messages_done" to "true","deliveries_done" to "false")
        assertEquals("https://example.test/api?download=true&deliveries_offset=20&sources_offset=2&messages_done=true&deliveries_done=false",SafeRequestPolicy.url(HttpRequest("https://example.test/api",queryParameters=query)))
    }
    @Test fun `transport rejects unsafe URLs and authorization forwarding tricks`() {
        listOf("http://example.test", "https://example.test?key=secret", "https://u:p@example.test", "https://example.test/%2e%2e").forEach {
            assertTrue(runCatching { SafeRequestPolicy.url(HttpRequest(it)) }.isFailure)
        }
        listOf("Host","Cookie","Proxy-Authorization").forEach { assertTrue(runCatching { SafeRequestPolicy.url(HttpRequest("https://example.test",headers=mapOf(it to "private"))) }.isFailure) }
        assertTrue(runCatching { SafeRequestPolicy.url(HttpRequest("https://example.test",headers=mapOf("Authorization" to "Bearer x\r\nHost: attacker"))) }.isFailure)
    }
    @Test fun `query metadata is allowlisted encoded and independent of bound endpoint`() {
        assertEquals("https://example.test/api?limit=100&cursor=a%2Fb%2B%3D",SafeRequestPolicy.url(HttpRequest("https://example.test/api",queryParameters=linkedMapOf("limit" to "100","cursor" to "a/b+="))))
        assertTrue(runCatching { SafeRequestPolicy.url(HttpRequest("https://example.test",queryParameters=mapOf("api_key" to "private"))) }.isFailure)
        assertTrue(runCatching { SafeRequestPolicy.url(HttpRequest("https://example.test",queryParameters=mapOf("cursor" to "x".repeat(2049)))) }.isFailure)
    }
    @Test fun `debug strings exclude URLs headers and response payload`() {
        val req=HttpRequest("https://private.test",headers=mapOf("Authorization" to "test-value"),body="private-content".toByteArray())
        listOf("private.test","test-value","private-content").forEach { assertFalse(req.toString().contains(it)) }
        assertFalse(HttpResponse(401,emptyMap(),"sensitive".toByteArray()).toString().contains("sensitive"))
    }
    @Test fun `invalid memory limits fail before networking`() {
        listOf(0,-1,Int.MAX_VALUE).forEach { assertTrue(runCatching { SafeRequestPolicy.url(HttpRequest("https://example.test",maxResponseBytes=it)) }.isFailure) }
    }
}
